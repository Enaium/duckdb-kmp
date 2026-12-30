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
