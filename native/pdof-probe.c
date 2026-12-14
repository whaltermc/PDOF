/*
 * PDOF - host check probe.
 * Copyright (C) 2026 PDOF contributors. GPLv2; see LICENSE.
 *
 * Prints one "ok <feature> ..." or "fail <feature> <errno detail>" line per
 * check. The app shows the failing line verbatim, so the user learns which
 * host feature blocks UML instead of reading "boot failed".
 *
 * Checks, in the order a UML boot needs them:
 *   arch        aarch64 guest binaries need an aarch64 host
 *   pagesize    4 KiB or 16 KiB; the bundled kernel must match
 *   kernel      release and version_code, for the report
 *   memfd       memfd_create(2), used by UML for guest memory
 *   ptrace      PTRACE_TRACEME + stop + PTRACE_CONT, which UML's tracing needs
 *   fork        fork/exec of a child, the guest's process model
 *   seccomp     /proc/self/status Seccomp field, reported (not judged)
 *   hostfs      a writable directory to pass as hostfs=...
 *
 * Usage: pdof-probe <workdir>
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <unistd.h>

static void ok(const char *name, const char *fmt, ...)
{
	va_list ap;
	printf("ok %s ", name);
	va_start(ap, fmt);
	vprintf(fmt, ap);
	va_end(ap);
	putchar('\n');
}

static void fail(const char *name, const char *fmt, ...)
{
	va_list ap;
	printf("fail %s ", name);
	va_start(ap, fmt);
	vprintf(fmt, ap);
	va_end(ap);
	putchar('\n');
}

static long version_code(int a, int b, int c)
{
	return (long)a << 16 | (long)b << 8 | (long)c;
}

static void check_arch(void)
{
	struct utsname u;
	if (uname(&u)) {
		fail("arch", "uname: %s", strerror(errno));
		return;
	}
	ok("arch", "%s", u.machine);
	if (strcmp(u.machine, "aarch64") != 0 && strcmp(u.machine, "arm64") != 0)
		fail("arch", "host is %s; the bundled guest is aarch64 only", u.machine);
}

static void check_pagesize(void)
{
	long ps = sysconf(_SC_PAGESIZE);
	if (ps == 4096 || ps == 16384)
		ok("pagesize", "%ld", ps);
	else
		fail("pagesize", "%ld (PDOF ships 4096 and 16384 kernels)", ps);
}

static void check_kernel(void)
{
	struct utsname u;
	int a = 0, b = 0, c = 0;
	if (uname(&u)) {
		fail("kernel", "uname: %s", strerror(errno));
		return;
	}
	sscanf(u.release, "%d.%d.%d", &a, &b, &c);
	ok("kernel", "%s (%ld)", u.release, version_code(a, b, c));
	if (version_code(a, b, c) < version_code(3, 17, 0))
		fail("kernel", "%s is too old; UML needs 3.17 or later", u.release);
}

static void check_memfd(void)
{
#ifdef SYS_memfd_create
	int fd = (int)syscall(SYS_memfd_create, "pdof-probe", 0);
	if (fd < 0) {
		fail("memfd", "memfd_create: %s", strerror(errno));
		return;
	}
	if (ftruncate(fd, 4096) == 0) ok("memfd", "fd=%d", fd);
	else fail("memfd", "ftruncate: %s", strerror(errno));
	close(fd);
#else
	fail("memfd", "memfd_create is not available in this libc");
#endif
}

static void check_ptrace(void)
{
	pid_t pid = fork();
	int status = 0;
	if (pid < 0) {
		fail("ptrace", "fork: %s", strerror(errno));
		return;
	}
	if (pid == 0) {
		if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) != 0) _exit(10);
		kill(getpid(), SIGSTOP);
		_exit(0);
	}
	if (waitpid(pid, &status, 0) < 0) {
		fail("ptrace", "waitpid: %s", strerror(errno));
		kill(pid, SIGKILL);
		return;
	}
	if (!WIFSTOPPED(status)) {
		fail("ptrace", "child did not stop (status %d)", status);
		kill(pid, SIGKILL);
		return;
	}
	if (ptrace(PTRACE_CONT, pid, NULL, NULL) != 0) {
		fail("ptrace", "PTRACE_CONT: %s", strerror(errno));
		kill(pid, SIGKILL);
		return;
	}
	waitpid(pid, &status, 0);
	ok("ptrace", "trace/stop/resume works");
}

static void check_seccomp(void)
{
	FILE *f = fopen("/proc/self/status", "r");
	char line[256];
	if (!f) {
		ok("seccomp", "unknown (%s)", strerror(errno));
		return;
	}
	while (fgets(line, sizeof(line), f)) {
		if (strncmp(line, "Seccomp:", 8) == 0) {
			char *val = line + 8;
			while (*val == ' ' || *val == '\t') val++;
			val[strcspn(val, "\n")] = 0;
			ok("seccomp", "mode %s (reported; UML does not need it off)", val);
			fclose(f);
			return;
		}
	}
	fclose(f);
	ok("seccomp", "field missing");
}

static void check_hostfs(const char *dir)
{
	char path[4096];
	if (!dir || !dir[0]) {
		fail("hostfs", "no workdir given");
		return;
	}
	snprintf(path, sizeof(path), "%s/hostfs-probe", dir);
	int fd = open(path, O_CREAT | O_WRONLY | O_TRUNC, 0644);
	if (fd < 0) {
		fail("hostfs", "%s: %s", path, strerror(errno));
		return;
	}
	if (write(fd, "ok", 2) != 2) fail("hostfs", "write: %s", strerror(errno));
	else ok("hostfs", "%s", path);
	close(fd);
	unlink(path);
}

int main(int argc, char **argv)
{
	(void)argc;
	setvbuf(stdout, NULL, _IOLBF, 0);
	printf("pdof-probe 1\n");
	check_arch();
	check_pagesize();
	check_kernel();
	check_memfd();
	check_ptrace();
	check_seccomp();
	check_hostfs(argc > 1 ? argv[1] : NULL);
	printf("done\n");
	return 0;
}
