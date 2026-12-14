/*
 * PDOF - guest-side bridge between wayvnc and the UML serial line.
 * Copyright (C) 2026 PDOF contributors. GPLv2; see LICENSE.
 *
 * wayvnc listens on a Unix socket inside the guest. The app talks RFB over
 * ssl2 (guest /dev/ttyS2, host vnc.sock), so this program copies bytes in
 * both directions and reconnects when either side goes away.
 *
 * Usage: pdof-vnc-bridge [-s /run/pdof/vnc.sock] [-d /dev/ttyS2]
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

static volatile sig_atomic_t running = 1;

static void on_sig(int sig)
{
	(void)sig;
	running = 0;
}

static void msleep(int ms)
{
	struct timespec ts = { ms / 1000, (long)(ms % 1000) * 1000000L };
	nanosleep(&ts, NULL);
}

static int connect_vnc(const char *path)
{
	struct sockaddr_un sa;
	int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
	if (fd < 0) return -1;
	memset(&sa, 0, sizeof(sa));
	sa.sun_family = AF_UNIX;
	snprintf(sa.sun_path, sizeof(sa.sun_path), "%s", path);
	if (connect(fd, (struct sockaddr *)&sa, sizeof(sa)) < 0) {
		close(fd);
		return -1;
	}
	return fd;
}

static int open_tty(const char *path)
{
	int fd = open(path, O_RDWR | O_NOCTTY | O_CLOEXEC);
	struct termios t;
	if (fd < 0) return -1;
	if (tcgetattr(fd, &t) == 0) {
		cfmakeraw(&t);
		cfsetispeed(&t, B115200);
		cfsetospeed(&t, B115200);
		t.c_cc[VMIN] = 1;
		t.c_cc[VTIME] = 0;
		tcsetattr(fd, TCSANOW, &t);
	}
	fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) & ~O_NONBLOCK);
	return fd;
}

/* Copies both directions until one side closes; returns when it does. */
static void pump(int a, int b)
{
	char buf[16384];
	for (;;) {
		struct pollfd p[2] = {
			{ .fd = a, .events = POLLIN },
			{ .fd = b, .events = POLLIN },
		};
		int r = poll(p, 2, 1000);
		if (!running) return;
		if (r < 0) {
			if (errno == EINTR) continue;
			return;
		}
		if (r == 0) continue;
		for (int i = 0; i < 2; i++) {
			if (!(p[i].revents & (POLLIN | POLLHUP | POLLERR))) continue;
			int from = p[i].fd;
			int to = i == 0 ? b : a;
			ssize_t n = read(from, buf, sizeof(buf));
			if (n <= 0) return;
			ssize_t off = 0;
			while (off < n) {
				ssize_t w = write(to, buf + off, (size_t)(n - off));
				if (w <= 0) {
					if (w < 0 && errno == EINTR) continue;
					return;
				}
				off += w;
			}
		}
	}
}

int main(int argc, char **argv)
{
	const char *sock_path = "/run/pdof/vnc.sock";
	const char *tty_path = "/dev/ttyS2";
	int vnc, tty;

	for (int i = 1; i < argc - 1; i++) {
		if (strcmp(argv[i], "-s") == 0) sock_path = argv[++i];
		else if (strcmp(argv[i], "-d") == 0) tty_path = argv[++i];
	}

	signal(SIGTERM, on_sig);
	signal(SIGINT, on_sig);
	signal(SIGPIPE, SIG_IGN);

	tty = open_tty(tty_path);
	if (tty < 0) {
		fprintf(stderr, "pdof-vnc-bridge: %s: %s\n", tty_path, strerror(errno));
		return 1;
	}
	fprintf(stderr, "pdof-vnc-bridge: bridging %s <-> %s\n", sock_path, tty_path);

	while (running) {
		vnc = connect_vnc(sock_path);
		if (vnc < 0) {
			/* wayvnc may not be up yet; retry quietly. */
			msleep(500);
			continue;
		}
		/* One RFB session at a time: a new connection means a new app run. */
		pump(vnc, tty);
		close(vnc);
		if (running) msleep(200);
	}
	close(tty);
	return 0;
}
