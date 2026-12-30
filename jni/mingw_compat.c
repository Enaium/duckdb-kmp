/*
 * MinGW compatibility shims for the Kotlin/Native MinGW klib.
 *
 * DuckDB and the embedded MinGW libstdc++.a are built with a current MinGW
 * toolchain compiled for the UCRT/POSIX time64 headers, while Kotlin/Native's
 * bundled sysroot carries the 2019 winpthreads library, which predates the
 * pthread_cond_timedwait64 alias. On x86_64 both time_t and the pthread
 * cond/mutex layouts are identical, so forwarding to the sysroot's
 * pthread_cond_timedwait is ABI-compatible.
 */
struct timespec;

int pthread_cond_timedwait(void *cond, void *mutex, const struct timespec *timeout);

int pthread_cond_timedwait64(void *cond, void *mutex, const struct timespec *timeout) {
    return pthread_cond_timedwait(cond, mutex, timeout);
}
