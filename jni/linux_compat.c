/*
 * Copyright (c) 2026 Enaium
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

/*
 * Compatibility shims for glibc symbols that are newer than Kotlin/Native's
 * Linux sysroot (glibc 2.19 on x64, 2.25 on arm64). A modern libstdc++.a
 * embedded next to DuckDB in the klib references these symbols; providing
 * them keeps the final binary linkable with the older sysroot.
 *
 * Deliberately header-free so it can be compiled with any target C compiler:
 *   gcc -O2 -fPIC -c linux_compat.c -o linux_compat.o
 *   ar rcs libduckdb_linux_shims.a linux_compat.o
 */

#include <stdarg.h>

typedef unsigned long size_t;
typedef unsigned int uint32_t;

/* libstdc++ checks this to skip locks during single-threaded startup. */
char __libc_single_threaded = 0;

long syscall(long number, ...);

#if defined(__x86_64__)
#define DUCKDB_KMP_SYS_GETRANDOM 318
#elif defined(__aarch64__)
#define DUCKDB_KMP_SYS_GETRANDOM 278
#else
#error "unsupported Linux architecture"
#endif

static int duckdb_kmp_getrandom(void *buffer, size_t length) {
  unsigned char *bytes = (unsigned char *)buffer;
  size_t done = 0;
  while (done < length) {
    long result = syscall(DUCKDB_KMP_SYS_GETRANDOM, bytes + done, length - done, 0u);
    if (result == -4 /* EINTR */) {
      continue;
    }
    if (result <= 0) {
      return -1;
    }
    done += (size_t)result;
  }
  return 0;
}

/* glibc 2.25+ (std::random_device). */
int getentropy(void *buffer, size_t length) {
  if (length > 256) {
    return -1;
  }
  return duckdb_kmp_getrandom(buffer, length);
}

/* glibc 2.36+ (std::random_device). */
uint32_t arc4random(void) {
  uint32_t value = 0;
  duckdb_kmp_getrandom(&value, sizeof(value));
  return value;
}

void arc4random_buf(void *buffer, size_t length) {
  duckdb_kmp_getrandom(buffer, length);
}

/* glibc 2.25+ (mbedtls_platform_zeroize). */
void explicit_bzero(void *buffer, size_t length) {
  volatile unsigned char *bytes = (volatile unsigned char *)buffer;
  while (length--) {
    *bytes++ = 0;
  }
}

/* glibc 2.25+ fortified explicit_bzero, emitted by newer headers. */
void __explicit_bzero_chk(void *buffer, size_t length, size_t buffer_length) {
  (void)buffer_length;
  explicit_bzero(buffer, length);
}

/* glibc 2.38+ C23 strtol family. Modern headers redirect strtol calls to
 * these symbols when building C++ code with C23 semantics. */
long strtol(const char *nptr, char **endptr, int base);
unsigned long strtoul(const char *nptr, char **endptr, int base);
long long strtoll(const char *nptr, char **endptr, int base);
unsigned long long strtoull(const char *nptr, char **endptr, int base);
long strtoimax(const char *nptr, char **endptr, int base);
unsigned long strtoumax(const char *nptr, char **endptr, int base);

long __isoc23_strtol(const char *nptr, char **endptr, int base) {
  return strtol(nptr, endptr, base);
}

unsigned long __isoc23_strtoul(const char *nptr, char **endptr, int base) {
  return strtoul(nptr, endptr, base);
}

long long __isoc23_strtoll(const char *nptr, char **endptr, int base) {
  return strtoll(nptr, endptr, base);
}

unsigned long long __isoc23_strtoull(const char *nptr, char **endptr, int base) {
  return strtoull(nptr, endptr, base);
}

long __isoc23_strtoimax(const char *nptr, char **endptr, int base) {
  return strtoimax(nptr, endptr, base);
}

unsigned long __isoc23_strtoumax(const char *nptr, char **endptr, int base) {
  return strtoumax(nptr, endptr, base);
}

/* glibc 2.38+ C23 scanf family. */
int vsscanf(const char *str, const char *format, va_list args);
int vfscanf(void *stream, const char *format, va_list args);
extern void *stdin;

int __isoc23_vsscanf(const char *str, const char *format, va_list args) {
  return vsscanf(str, format, args);
}

int __isoc23_vfscanf(void *stream, const char *format, va_list args) {
  return vfscanf(stream, format, args);
}

int __isoc23_vscanf(const char *format, va_list args) {
  return vfscanf(stdin, format, args);
}

int __isoc23_sscanf(const char *str, const char *format, ...) {
  va_list args;
  va_start(args, format);
  int result = vsscanf(str, format, args);
  va_end(args);
  return result;
}

int __isoc23_fscanf(void *stream, const char *format, ...) {
  va_list args;
  va_start(args, format);
  int result = vfscanf(stream, format, args);
  va_end(args);
  return result;
}

int __isoc23_scanf(const char *format, ...) {
  va_list args;
  va_start(args, format);
  int result = vfscanf(stdin, format, args);
  va_end(args);
  return result;
}

/* glibc 2.30+ condition variable wait against an arbitrary clock. The
 * Kotlin/Native sysroot only has pthread_cond_timedwait (CLOCK_REALTIME),
 * so translate CLOCK_MONOTONIC deadlines to realtime deadlines. */
struct duckdb_kmp_timespec {
  long tv_sec;
  long tv_nsec;
};

int pthread_cond_timedwait(void *cond, void *mutex, const struct duckdb_kmp_timespec *abstime);
int clock_gettime(int clock_id, struct duckdb_kmp_timespec *time);

#define DUCKDB_KMP_CLOCK_REALTIME 0
#define DUCKDB_KMP_CLOCK_MONOTONIC 1

int pthread_cond_clockwait(void *cond, void *mutex, int clock_id,
                           const struct duckdb_kmp_timespec *abstime) {
  if (abstime == 0) {
    return 22 /* EINVAL */;
  }
  if (clock_id != DUCKDB_KMP_CLOCK_MONOTONIC) {
    return pthread_cond_timedwait(cond, mutex, abstime);
  }
  struct duckdb_kmp_timespec mono_now;
  struct duckdb_kmp_timespec real_now;
  if (clock_gettime(DUCKDB_KMP_CLOCK_MONOTONIC, &mono_now) != 0 ||
      clock_gettime(DUCKDB_KMP_CLOCK_REALTIME, &real_now) != 0) {
    return -1;
  }
  long long delta_ns =
      (long long)(abstime->tv_sec - mono_now.tv_sec) * 1000000000LL +
      (long long)(abstime->tv_nsec - mono_now.tv_nsec);
  long long deadline_sec = (long long)real_now.tv_sec + delta_ns / 1000000000LL;
  long long deadline_ns = (long long)real_now.tv_nsec + delta_ns % 1000000000LL;
  if (deadline_ns >= 1000000000LL) {
    deadline_sec++;
    deadline_ns -= 1000000000LL;
  } else if (deadline_ns < 0) {
    deadline_sec--;
    deadline_ns += 1000000000LL;
  }
  struct duckdb_kmp_timespec real_deadline;
  real_deadline.tv_sec = (long)deadline_sec;
  real_deadline.tv_nsec = (long)deadline_ns;
  return pthread_cond_timedwait(cond, mutex, &real_deadline);
}
