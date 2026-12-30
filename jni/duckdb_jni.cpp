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

#include <jni.h>

#include <cstdint>
#include <cstring>
#include <exception>
#include <string>
#include <vector>

#include "duckdb_kmp.h"

namespace {

constexpr int32_t ERROR_BUFFER_SIZE = 4096;

void throw_duckdb_exception(JNIEnv *env, const char *message) {
  if (!env) {
    return;
  }
  jclass cls = env->FindClass("cn/enaium/duckdb/DuckDBException");
  if (!cls) {
    return;
  }
  env->ThrowNew(cls, (message && message[0] != '\0') ? message : "DuckDB error");
  env->DeleteLocalRef(cls);
}

std::vector<uint8_t> to_bytes(JNIEnv *env, jbyteArray array) {
  std::vector<uint8_t> result;
  if (!array) {
    return result;
  }
  jsize length = env->GetArrayLength(array);
  if (length <= 0) {
    return result;
  }
  result.resize(static_cast<size_t>(length));
  env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte *>(result.data()));
  return result;
}

jbyteArray to_byte_array(JNIEnv *env, const uint8_t *data, int64_t length) {
  if (length < 0) {
    return nullptr;
  }
  jbyteArray array = env->NewByteArray(static_cast<jsize>(length));
  if (!array) {
    return nullptr;
  }
  if (length > 0) {
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(length),
                            reinterpret_cast<const jbyte *>(data));
  }
  return array;
}

const char *str_or_null(const std::vector<uint8_t> &bytes, std::string &storage) {
  if (bytes.empty()) {
    return nullptr;
  }
  storage.assign(reinterpret_cast<const char *>(bytes.data()), bytes.size());
  return storage.c_str();
}

} // namespace

#define JNI_TRY try {
#define JNI_CATCH_RETURN(value)                                                                      \
  }                                                                                                  \
  catch (const std::exception &e) {                                                                  \
    throw_duckdb_exception(env, e.what());                                                           \
    return value;                                                                                    \
  }                                                                                                  \
  catch (...) {                                                                                      \
    throw_duckdb_exception(env, "unknown native error");                                             \
    return value;                                                                                    \
  }

extern "C" {

JNIEXPORT jstring JNICALL Java_cn_enaium_duckdb_Jni_nativeLibraryVersion(JNIEnv *env,
                                                                         jobject thiz) {
  (void)thiz;
  JNI_TRY
  const char *version = duckdb_kmp_library_version();
  return env->NewStringUTF(version ? version : "");
  JNI_CATCH_RETURN(nullptr)
}

JNIEXPORT jlong JNICALL Java_cn_enaium_duckdb_Jni_nativeOpen(JNIEnv *env, jobject thiz,
                                                              jbyteArray path,
                                                              jbyteArray config) {
  (void)thiz;
  JNI_TRY
  auto path_bytes = to_bytes(env, path);
  auto config_bytes = to_bytes(env, config);
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  std::string path_storage;
  const char *path_ptr = nullptr;
  if (!path_bytes.empty()) {
    path_storage.assign(reinterpret_cast<const char *>(path_bytes.data()), path_bytes.size());
    path_ptr = path_storage.c_str();
  }
  int32_t path_len = path_ptr ? static_cast<int32_t>(path_bytes.size()) : 0;
  duckdb_kmp_database database = nullptr;
  if (duckdb_kmp_open(path_ptr, path_len, config_bytes.empty() ? nullptr : config_bytes.data(),
                      static_cast<int32_t>(config_bytes.size()), &database, error,
                      ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
    return 0;
  }
  return reinterpret_cast<jlong>(database);
  JNI_CATCH_RETURN(0)
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeClose(JNIEnv *env, jobject thiz,
                                                              jlong database) {
  (void)env;
  (void)thiz;
  duckdb_kmp_close(reinterpret_cast<duckdb_kmp_database>(database));
}

JNIEXPORT jlong JNICALL Java_cn_enaium_duckdb_Jni_nativeConnect(JNIEnv *env, jobject thiz,
                                                                 jlong database) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  duckdb_kmp_connection connection = nullptr;
  if (duckdb_kmp_connect(reinterpret_cast<duckdb_kmp_database>(database), &connection, error,
                         ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
    return 0;
  }
  return reinterpret_cast<jlong>(connection);
  JNI_CATCH_RETURN(0)
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeDisconnect(JNIEnv *env, jobject thiz,
                                                                   jlong connection) {
  (void)env;
  (void)thiz;
  duckdb_kmp_disconnect(reinterpret_cast<duckdb_kmp_connection>(connection));
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeInterrupt(JNIEnv *env, jobject thiz,
                                                                  jlong connection) {
  (void)env;
  (void)thiz;
  duckdb_kmp_interrupt(reinterpret_cast<duckdb_kmp_connection>(connection));
}

JNIEXPORT jbyteArray JNICALL Java_cn_enaium_duckdb_Jni_nativeQuery(JNIEnv *env, jobject thiz,
                                                                    jlong connection,
                                                                    jbyteArray sql) {
  (void)thiz;
  JNI_TRY
  auto sql_bytes = to_bytes(env, sql);
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  int64_t size = 0;
  uint8_t *result = duckdb_kmp_query(
      reinterpret_cast<duckdb_kmp_connection>(connection),
      reinterpret_cast<const char *>(sql_bytes.data()), static_cast<int32_t>(sql_bytes.size()),
      &size, error, ERROR_BUFFER_SIZE);
  if (!result) {
    throw_duckdb_exception(env, error);
    return nullptr;
  }
  jbyteArray array = to_byte_array(env, result, size);
  duckdb_kmp_free(result);
  return array;
  JNI_CATCH_RETURN(nullptr)
}

JNIEXPORT jlong JNICALL Java_cn_enaium_duckdb_Jni_nativePrepare(JNIEnv *env, jobject thiz,
                                                                 jlong connection,
                                                                 jbyteArray sql) {
  (void)thiz;
  JNI_TRY
  auto sql_bytes = to_bytes(env, sql);
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  duckdb_kmp_prepared prepared = nullptr;
  if (duckdb_kmp_prepare(reinterpret_cast<duckdb_kmp_connection>(connection),
                         reinterpret_cast<const char *>(sql_bytes.data()),
                         static_cast<int32_t>(sql_bytes.size()), &prepared, error,
                         ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
    return 0;
  }
  return reinterpret_cast<jlong>(prepared);
  JNI_CATCH_RETURN(0)
}

JNIEXPORT jint JNICALL Java_cn_enaium_duckdb_Jni_nativePreparedParameterCount(JNIEnv *env,
                                                                               jobject thiz,
                                                                               jlong prepared) {
  (void)env;
  (void)thiz;
  return duckdb_kmp_prepared_parameter_count(
      reinterpret_cast<duckdb_kmp_prepared>(prepared));
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeClearBindings(JNIEnv *env, jobject thiz,
                                                                      jlong prepared) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_clear_bindings(reinterpret_cast<duckdb_kmp_prepared>(prepared), error,
                                ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeBindValue(JNIEnv *env, jobject thiz,
                                                                  jlong prepared, jint index,
                                                                  jbyteArray value) {
  (void)thiz;
  JNI_TRY
  auto value_bytes = to_bytes(env, value);
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_bind_value(reinterpret_cast<duckdb_kmp_prepared>(prepared), index,
                            value_bytes.data(), static_cast<int32_t>(value_bytes.size()), error,
                            ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT jbyteArray JNICALL Java_cn_enaium_duckdb_Jni_nativeExecutePrepared(
    JNIEnv *env, jobject thiz, jlong prepared) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  int64_t size = 0;
  uint8_t *result = duckdb_kmp_execute_prepared(
      reinterpret_cast<duckdb_kmp_prepared>(prepared), &size, error, ERROR_BUFFER_SIZE);
  if (!result) {
    throw_duckdb_exception(env, error);
    return nullptr;
  }
  jbyteArray array = to_byte_array(env, result, size);
  duckdb_kmp_free(result);
  return array;
  JNI_CATCH_RETURN(nullptr)
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeDestroyPrepared(JNIEnv *env, jobject thiz,
                                                                        jlong prepared) {
  (void)env;
  (void)thiz;
  duckdb_kmp_prepared_destroy(reinterpret_cast<duckdb_kmp_prepared>(prepared));
}

JNIEXPORT jlong JNICALL Java_cn_enaium_duckdb_Jni_nativeAppenderCreate(
    JNIEnv *env, jobject thiz, jlong connection, jbyteArray schema, jbyteArray table) {
  (void)thiz;
  JNI_TRY
  auto schema_bytes = to_bytes(env, schema);
  auto table_bytes = to_bytes(env, table);
  std::string schema_storage;
  const char *schema_ptr = str_or_null(schema_bytes, schema_storage);
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  duckdb_kmp_appender appender = nullptr;
  if (duckdb_kmp_appender_create(
          reinterpret_cast<duckdb_kmp_connection>(connection), schema_ptr,
          schema_ptr ? static_cast<int32_t>(schema_bytes.size()) : 0,
          reinterpret_cast<const char *>(table_bytes.data()),
          static_cast<int32_t>(table_bytes.size()), &appender, error, ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
    return 0;
  }
  return reinterpret_cast<jlong>(appender);
  JNI_CATCH_RETURN(0)
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeAppendValue(JNIEnv *env, jobject thiz,
                                                                   jlong appender,
                                                                   jbyteArray value) {
  (void)thiz;
  JNI_TRY
  auto value_bytes = to_bytes(env, value);
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_append_value(reinterpret_cast<duckdb_kmp_appender>(appender),
                              value_bytes.data(), static_cast<int32_t>(value_bytes.size()),
                              error, ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeAppendDefault(JNIEnv *env, jobject thiz,
                                                                      jlong appender) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_append_default(reinterpret_cast<duckdb_kmp_appender>(appender), error,
                                ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeAppenderEndRow(JNIEnv *env, jobject thiz,
                                                                       jlong appender) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_appender_end_row(reinterpret_cast<duckdb_kmp_appender>(appender), error,
                                  ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeAppenderFlush(JNIEnv *env, jobject thiz,
                                                                      jlong appender) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_appender_flush(reinterpret_cast<duckdb_kmp_appender>(appender), error,
                                ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT void JNICALL Java_cn_enaium_duckdb_Jni_nativeAppenderClose(JNIEnv *env, jobject thiz,
                                                                      jlong appender) {
  (void)thiz;
  JNI_TRY
  char error[ERROR_BUFFER_SIZE];
  error[0] = '\0';
  if (duckdb_kmp_appender_close(reinterpret_cast<duckdb_kmp_appender>(appender), error,
                                ERROR_BUFFER_SIZE) != 0) {
    throw_duckdb_exception(env, error);
  }
  JNI_CATCH_RETURN(void())
}

JNIEXPORT jint JNICALL Java_cn_enaium_duckdb_Jni_nativeConfigCount(JNIEnv *env, jobject thiz) {
  (void)env;
  (void)thiz;
  return duckdb_kmp_config_count();
}

JNIEXPORT jobjectArray JNICALL Java_cn_enaium_duckdb_Jni_nativeConfigFlag(JNIEnv *env,
                                                                           jobject thiz,
                                                                           jint index) {
  (void)thiz;
  JNI_TRY
  const char *name = nullptr;
  const char *description = nullptr;
  if (duckdb_kmp_config_flag(index, &name, &description) != 0) {
    return nullptr;
  }
  jclass string_cls = env->FindClass("java/lang/String");
  if (!string_cls) {
    return nullptr;
  }
  jobjectArray array = env->NewObjectArray(2, string_cls, nullptr);
  env->DeleteLocalRef(string_cls);
  if (!array) {
    return nullptr;
  }
  jstring name_str = env->NewStringUTF(name ? name : "");
  jstring description_str = env->NewStringUTF(description ? description : "");
  if (name_str) {
    env->SetObjectArrayElement(array, 0, name_str);
    env->DeleteLocalRef(name_str);
  }
  if (description_str) {
    env->SetObjectArrayElement(array, 1, description_str);
    env->DeleteLocalRef(description_str);
  }
  return array;
  JNI_CATCH_RETURN(nullptr)
}

} // extern "C"
