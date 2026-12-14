/*
 * PDOF - User-Mode Linux supervisor.
 * Copyright (C) 2026 PDOF contributors. GPLv2; see LICENSE.
 *
 * The channel model follows Podroid's UML supervisor (podroid-uml.c, GPLv2):
 * one Unix socket per guest channel, handed to the kernel as con0=fd: and
 * sslN=fd:, PDEATHSIG so the VM dies with the app, and a graceful window
 * before SIGKILL. Podroid's guest-less QEMU SLIRP router is removed: PDOF has
 * no guest NIC (DECISIONS.md D2) and the display travels over ssl2.
 *
 * Usage:
 *   pdof-uml <workdir> -- <kernel> [kernel params...]
 *
 * Channels, created in <workdir>:
 *   serial.sock  con0  kernel console; also appended to <workdir>/console.log
 *   shell.sock   ssl0  guest /dev/ttyS0 (debug root shell)
 *   ctrl.sock    ssl1  guest /dev/ttyS1 (pdof-power listens for "poweroff")
 *   vnc.sock     ssl2  guest /dev/ttyS2 (pdof-vnc-bridge <-> wayvnc)
 *
 * Env:
 *   PDOF_UML_STUB  stub executable passed to the kernel as stub_exe=...
 *   TMPDIR, HOME   UML's umid directory lives in $TMPDIR/.uml
 *
 * Stop: SIGTERM/SIGINT/SIGHUP write "poweroff\n" to the control channel, wait
 * up to 45 s, then SIGKILL the process group. Exit status is the kernel's,
 * else 128 + the signal that killed it.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define NCH 4
#define CH_CONSOLE 0
#define CH_SHELL 1
#define CH_CTRL 2
#define CH_VNC 3

#define IOBUF 32768
#define CONSOLE_RING 65536
#define STOP_GRACE_MS 45000

struct chan {
	const char *name;
	int to_guest;   /* supervisor writes: guest input */
	int from_guest; /* supervisor reads: guest output */
	int dup;        /* both are the same fd */
	int lfd;
	int cfd;
	char path[PATH_MAX + 64];
	char in[IOBUF];  /* client -> guest, pending */
	size_t in_off, in_len;
	char out[IOBUF]; /* guest -> client, pending */
	size_t out_off, out_len;
	/* Console only: recent output replayed to the next client, so the app
	 * sees the boot log even when it connects a moment after the kernel. */
	char *ring;
	size_t cap, head, len;
	int replay;
};

static struct chan ch[NCH] = {
	{ .name = "serial.sock", .to_guest = -1, .from_guest = -1, .lfd = -1, .cfd = -1 },
	{ .name = "shell.sock", .to_guest = -1, .from_guest = -1, .lfd = -1, .cfd = -1 },
	{ .name = "ctrl.sock", .to_guest = -1, .from_guest = -1, .lfd = -1, .cfd = -1 },
	{ .name = "vnc.sock", .to_guest = -1, .from_guest = -1, .lfd = -1, .cfd = -1 },
};

static volatile sig_atomic_t stop_req;
static int wake_pipe[2] = { -1, -1 };
static int console_log = -1;
static char workdir[PATH_MAX];

static void on_signal(int sig)
{
	int saved = errno;
	(void)sig;
	stop_req = 1;
	(void)!write(wake_pipe[1], "s", 1);
	errno = saved;
}

static long long now_ms(void)
{
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static int set_nonblock(int fd)
{
	int fl = fcntl(fd, F_GETFL, 0);
	if (fl < 0) return -1;
	return fcntl(fd, F_SETFL, fl | O_NONBLOCK);
}

static void ring_push(struct chan *c, const char *buf, size_t n)
{
	if (!c->ring || c->cap == 0) return;
	if (n > c->cap) {
		buf += n - c->cap;
		n = c->cap;
	}
	for (size_t i = 0; i < n; i++) {
		size_t tail = (c->head + c->len) % c->cap;
		c->ring[tail] = buf[i];
		if (c->len < c->cap) c->len++;
		else c->head = (c->head + 1) % c->cap;
	}
}

static size_t ring_pop(struct chan *c, char *buf, size_t n)
{
	size_t got = 0;
	while (got < n && c->len > 0) {
		buf[got++] = c->ring[c->head];
		c->head = (c->head + 1) % c->cap;
		c->len--;
	}
	return got;
}

static void close_client(struct chan *c)
{
	if (c->cfd >= 0) close(c->cfd);
	c->cfd = -1;
	c->in_off = c->in_len = 0;
	c->out_off = c->out_len = 0;
	c->replay = 0;
}

static void cleanup(void)
{
	for (int i = 0; i < NCH; i++) {
		struct chan *c = &ch[i];
		close_client(c);
		if (c->lfd >= 0) close(c->lfd);
		if (c->dup) {
			if (c->from_guest >= 0) close(c->from_guest);
		} else {
			if (c->to_guest >= 0) close(c->to_guest);
			if (c->from_guest >= 0 && c->from_guest != c->to_guest) close(c->from_guest);
		}
		c->lfd = c->to_guest = c->from_guest = -1;
		if (c->path[0]) unlink(c->path);
	}
	if (console_log >= 0) close(console_log);
	console_log = -1;
	if (ch[CH_CONSOLE].ring) free(ch[CH_CONSOLE].ring);
	ch[CH_CONSOLE].ring = NULL;
}

int main(int argc, char **argv)
{
	int ssl[3][2], out_pipe[2], in_pipe[2];
	char **kav;
	int kavn = 0;
	struct pollfd *pfd;
	sigset_t block, old;
	pid_t pid;
	int status = 0;

	if (argc < 5 || strcmp(argv[2], "--") != 0) {
		fprintf(stderr, "usage: %s <workdir> -- <kernel> [params...]\n", argv[0]);
		return 2;
	}
	snprintf(workdir, sizeof(workdir), "%s", argv[1]);
	if (mkdir(workdir, 0755) && errno != EEXIST) {
		perror("pdof-uml: mkdir workdir");
		return 1;
	}
	if (pipe(wake_pipe)) {
		perror("pdof-uml: pipe");
		return 1;
	}
	for (int i = 0; i < 2; i++) {
		set_nonblock(wake_pipe[i]);
		fcntl(wake_pipe[i], F_SETFD, FD_CLOEXEC);
	}

	/* Console: two pipes, so UML gets distinct read and write fds. */
	if (pipe(out_pipe) || pipe(in_pipe)) {
		perror("pdof-uml: pipe");
		return 1;
	}
	ch[CH_CONSOLE].from_guest = out_pipe[0];
	ch[CH_CONSOLE].to_guest = in_pipe[1];
	set_nonblock(out_pipe[0]);
	set_nonblock(in_pipe[1]);
	for (int i = 0; i < 2; i++) {
		fcntl(in_pipe[i], F_SETFD, FD_CLOEXEC);
		fcntl(out_pipe[i], F_SETFD, FD_CLOEXEC);
	}

	{
		char log_path[PATH_MAX + 16];
		snprintf(log_path, sizeof(log_path), "%s/console.log", workdir);
		console_log = open(log_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
		if (console_log < 0) perror("pdof-uml: console.log");
	}

	for (int i = 0; i < 3; i++) {
		if (socketpair(AF_UNIX, SOCK_STREAM, 0, ssl[i])) {
			perror("pdof-uml: socketpair");
			return 1;
		}
		ch[i + 1].to_guest = ssl[i][0];
		ch[i + 1].from_guest = ssl[i][0];
		ch[i + 1].dup = 1;
		set_nonblock(ssl[i][0]);
		fcntl(ssl[i][1], F_SETFD, FD_CLOEXEC);
	}

	/* Kernel argv: fd numbers are final before fork. */
	kav = calloc(768, sizeof(char *));
	if (!kav) return 1;
	kav[kavn++] = argv[3];
	for (int i = 4; i < argc; i++) kav[kavn++] = argv[i];
	{
		static char cons_arg[64], ssl_arg[3][64], stub_arg[PATH_MAX + 16];
		const char *stub = getenv("PDOF_UML_STUB");
		snprintf(cons_arg, sizeof(cons_arg), "con0=fd:%d,fd:%d", in_pipe[0], out_pipe[1]);
		kav[kavn++] = cons_arg;
		for (int i = 0; i < 3; i++) {
			snprintf(ssl_arg[i], sizeof(ssl_arg[i]), "ssl%d=fd:%d", i, ssl[i][1]);
			kav[kavn++] = ssl_arg[i];
		}
		if (stub && stub[0]) {
			snprintf(stub_arg, sizeof(stub_arg), "stub_exe=%s", stub);
			kav[kavn++] = stub_arg;
		}
		kav[kavn] = NULL;
	}

	/* Listeners exist before the kernel starts, so the app can connect early. */
	for (int i = 0; i < NCH; i++) {
		struct chan *c = &ch[i];
		struct sockaddr_un sa;
		snprintf(c->path, sizeof(c->path), "%s/%s", workdir, c->name);
		unlink(c->path);
		c->lfd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
		if (c->lfd < 0) {
			perror("pdof-uml: socket");
			cleanup();
			return 1;
		}
		memset(&sa, 0, sizeof(sa));
		sa.sun_family = AF_UNIX;
		snprintf(sa.sun_path, sizeof(sa.sun_path), "%s", c->path);
		if (bind(c->lfd, (struct sockaddr *)&sa, sizeof(sa)) < 0 || listen(c->lfd, 4) < 0) {
			perror("pdof-uml: bind/listen");
			cleanup();
			return 1;
		}
		set_nonblock(c->lfd);
	}

	/* 64 KiB of boot log is replayed to the first client. */
	ch[CH_CONSOLE].cap = CONSOLE_RING;
	ch[CH_CONSOLE].ring = calloc(1, ch[CH_CONSOLE].cap);
	if (!ch[CH_CONSOLE].ring) {
		fprintf(stderr, "pdof-uml: out of memory\n");
		cleanup();
		return 1;
	}

	signal(SIGPIPE, SIG_IGN);
	pid = fork();
	if (pid < 0) {
		perror("pdof-uml: fork");
		cleanup();
		return 1;
	}
	if (pid == 0) {
		fcntl(in_pipe[0], F_SETFD, 0);
		fcntl(out_pipe[1], F_SETFD, 0);
		for (int i = 0; i < 3; i++) fcntl(ssl[i][1], F_SETFD, 0);
		signal(SIGTERM, SIG_DFL);
		signal(SIGINT, SIG_DFL);
		signal(SIGHUP, SIG_DFL);
		signal(SIGPIPE, SIG_DFL);
		prctl(PR_SET_PDEATHSIG, SIGTERM);
		setpgid(0, 0);
		if (getppid() == 1) _exit(127);
		execv(kav[0], kav);
		fprintf(stderr, "pdof-uml: exec %s: %s\n", kav[0], strerror(errno));
		_exit(127);
	}
	setpgid(pid, pid);

	close(in_pipe[0]);
	close(out_pipe[1]);
	for (int i = 0; i < 3; i++) close(ssl[i][1]);

	signal(SIGTERM, on_signal);
	signal(SIGINT, on_signal);
	signal(SIGHUP, on_signal);
	sigemptyset(&block);
	sigaddset(&block, SIGTERM);
	sigaddset(&block, SIGINT);
	sigaddset(&block, SIGHUP);
	sigprocmask(SIG_BLOCK, &block, &old);

	pfd = calloc(1 + NCH * 3, sizeof(struct pollfd));
	if (!pfd) {
		cleanup();
		return 1;
	}

	for (;;) {
		struct timespec ts = { 0, 200 * 1000 * 1000 };
		int nfd = 0, ready;

		pfd[nfd].fd = wake_pipe[0];
		pfd[nfd].events = POLLIN;
		nfd++;

		for (int i = 0; i < NCH; i++) {
			struct chan *c = &ch[i];
			if (c->from_guest >= 0) {
				short ev = POLLIN;
				if (c->in_len > c->in_off) ev |= POLLOUT;
				pfd[nfd].fd = c->from_guest;
				pfd[nfd].events = ev;
				nfd++;
			}
			if (c->cfd >= 0) {
				pfd[nfd].fd = c->cfd;
				pfd[nfd].events = POLLIN | (c->out_len > c->out_off ? POLLOUT : 0);
				nfd++;
			}
			if (c->lfd >= 0) {
				pfd[nfd].fd = c->lfd;
				pfd[nfd].events = POLLIN;
				nfd++;
			}
		}

		sigprocmask(SIG_SETMASK, &old, NULL);
		ready = ppoll(pfd, nfd, &ts, NULL);
		sigprocmask(SIG_BLOCK, &block, NULL);

		if (stop_req) break;
		if (ready < 0 && errno != EINTR) break;

		{
			char junk[64];
			while (read(wake_pipe[0], junk, sizeof(junk)) > 0) {}
		}

		/* 1. Accept. */
		for (int i = 0; i < NCH; i++) {
			struct chan *c = &ch[i];
			int fd;
			if (c->lfd < 0) continue;
			fd = accept4(c->lfd, NULL, NULL, SOCK_CLOEXEC | SOCK_NONBLOCK);
			if (fd >= 0) {
				close_client(c);
				c->cfd = fd;
				c->replay = (c->cap > 0 && c->len > 0);
			}
		}

		/* 2. Guest -> supervisor. */
		for (int i = 0; i < NCH; i++) {
			struct chan *c = &ch[i];
			char buf[8192];
			ssize_t n;
			if (c->from_guest < 0) continue;
			while ((n = read(c->from_guest, buf, sizeof(buf))) > 0) {
				if (c == &ch[CH_CONSOLE] && console_log >= 0) {
					ssize_t w = write(console_log, buf, (size_t)n);
					(void)w;
				}
				if (c->cap > 0) ring_push(c, buf, (size_t)n);
				if (c->cfd < 0) continue; /* no viewer: drop, the kernel never blocks */
				size_t space = sizeof(c->out) - c->out_len;
				size_t take = (size_t)n < space ? (size_t)n : space;
				memcpy(c->out + c->out_len, buf, take);
				c->out_len += take;
				if (take < (size_t)n) close_client(c); /* viewer too slow */
			}
			if (n == 0) {
				/* The kernel closed this channel: nothing to do, the
				 * process exit below ends the run. */
			}
		}

		/* 3. Supervisor -> guest. */
		for (int i = 0; i < NCH; i++) {
			struct chan *c = &ch[i];
			ssize_t n;
			if (c->to_guest < 0 || c->in_len == c->in_off) continue;
			n = write(c->to_guest, c->in + c->in_off, c->in_len - c->in_off);
			if (n > 0) {
				c->in_off += (size_t)n;
				if (c->in_off == c->in_len) c->in_off = c->in_len = 0;
			} else if (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
				c->in_off = c->in_len = 0;
			}
		}

		/* 4. Supervisor -> client. */
		for (int i = 0; i < NCH; i++) {
			struct chan *c = &ch[i];
			ssize_t n;
			if (c->cfd < 0) continue;
			if (c->replay && c->len > 0) {
				char buf[4096];
				size_t got = ring_pop(c, buf, sizeof(buf));
				if (got > 0) {
					ssize_t w = write(c->cfd, buf, got);
					if (w < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
						close_client(c);
						continue;
					}
					if (w > 0 && (size_t)w < got) {
						/* Client is slow: put the rest back at the head. */
						size_t back = got - (size_t)w;
						for (size_t k = 0; k < back; k++) {
							c->head = (c->head + c->cap - 1) % c->cap;
							c->ring[c->head] = buf[(size_t)w + k];
							c->len++;
						}
					}
				}
				if (c->len == 0) c->replay = 0;
			}
			if (c->out_len == c->out_off) continue;
			n = write(c->cfd, c->out + c->out_off, c->out_len - c->out_off);
			if (n > 0) {
				c->out_off += (size_t)n;
				if (c->out_off == c->out_len) c->out_off = c->out_len = 0;
			} else if (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
				close_client(c);
			}
		}

		/* 5. Client -> guest. */
		for (int i = 0; i < NCH; i++) {
			struct chan *c = &ch[i];
			char buf[4096];
			ssize_t n;
			if (c->cfd < 0) continue;
			n = read(c->cfd, buf, sizeof(buf));
			if (n > 0) {
				size_t space = sizeof(c->in) - c->in_len;
				size_t take = (size_t)n < space ? (size_t)n : space;
				memcpy(c->in + c->in_len, buf, take);
				c->in_len += take;
			} else if (n == 0) {
				close_client(c);
			} else if (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
				close_client(c);
			}
		}

		/* 6. Kernel exit. */
		if (waitpid(pid, &status, WNOHANG) == pid) {
			cleanup();
			if (WIFEXITED(status)) return WEXITSTATUS(status);
			if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
			return 1;
		}
	}

	/* Graceful stop: ask the guest to power off, keep the console draining so
	 * the shutdown lines reach console.log and the app, then force it. */
	{
		const char *msg = "poweroff\n";
		ssize_t ignored = write(ch[CH_CTRL].to_guest, msg, strlen(msg));
		long long deadline = now_ms() + STOP_GRACE_MS;
		(void)ignored;
		while (now_ms() < deadline) {
			char buf[4096];
			ssize_t n;
			pid_t r = waitpid(pid, &status, WNOHANG);
			if (r == pid) break;
			if (r < 0 && errno == ECHILD) break;
			while ((n = read(ch[CH_CONSOLE].from_guest, buf, sizeof(buf))) > 0) {
				if (console_log >= 0) {
					ssize_t w = write(console_log, buf, (size_t)n);
					(void)w;
				}
				if (ch[CH_CONSOLE].cfd >= 0) {
					ssize_t w = write(ch[CH_CONSOLE].cfd, buf, (size_t)n);
					(void)w;
				}
			}
			usleep(100 * 1000);
		}
		/* The kernel may have exited with output still in the pipe. */
		{
			char buf[4096];
			ssize_t n;
			while ((n = read(ch[CH_CONSOLE].from_guest, buf, sizeof(buf))) > 0) {
				if (console_log >= 0) {
					ssize_t w = write(console_log, buf, (size_t)n);
					(void)w;
				}
				if (ch[CH_CONSOLE].cfd >= 0) {
					ssize_t w = write(ch[CH_CONSOLE].cfd, buf, (size_t)n);
					(void)w;
				}
			}
		}
		if (waitpid(pid, &status, WNOHANG) == 0) {
			kill(-pid, SIGKILL);
			kill(pid, SIGKILL);
			for (int i = 0; i < 50; i++) {
				if (waitpid(pid, &status, WNOHANG) == pid) break;
				usleep(100 * 1000);
			}
		}
	}

	cleanup();
	if (WIFEXITED(status)) return WEXITSTATUS(status);
	if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
	return 1;
}
