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

#include "duckdb_kmp.h"

#include "duckdb.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <new>
#include <string>
#include <vector>

namespace {

struct KmpDatabase {
  duckdb_database database = nullptr;
};

struct KmpConnection {
  duckdb_connection connection = nullptr;
};

struct KmpPrepared {
  duckdb_prepared_statement statement = nullptr;
};

struct KmpAppender {
  duckdb_appender appender = nullptr;
};

#ifdef DUCKDB_KMP_ENABLE_STATIC_EXTENSIONS
extern "C" int32_t duckdb_register_static_extensions(void);

// Registers the DuckDB extensions that were statically linked into the
// libduckdb_static.a build (core_functions, parquet, json, icu). Must happen
// before the first database instance is created.
int32_t ensure_static_extensions() {
  static const int32_t result = duckdb_register_static_extensions();
  return result;
}
#else
int32_t ensure_static_extensions() {
  return 0;
}
#endif

void copy_error(char *err, int32_t err_len, const std::string &message) {
  if (!err || err_len <= 0) {
    return;
  }
  size_t n = std::min(message.size(), static_cast<size_t>(err_len - 1));
  if (n > 0) {
    std::memcpy(err, message.data(), n);
  }
  err[n] = '\0';
}

std::string std_string(const char *value) {
  return value ? std::string(value) : std::string();
}

// ============================================================================
// Little-endian writers/readers
// ============================================================================

struct Buffer {
  uint8_t *data = nullptr;
  size_t size = 0;
  size_t capacity = 0;
  bool failed = false;
  std::string error;

  Buffer() = default;
  Buffer(const Buffer &) = delete;
  Buffer &operator=(const Buffer &) = delete;

  ~Buffer() {
    std::free(data);
  }

  void fail(const std::string &message) {
    if (!failed) {
      failed = true;
      error = message;
    }
  }

  bool reserve(size_t extra) {
    if (failed) {
      return false;
    }
    if (extra > std::numeric_limits<size_t>::max() - size) {
      fail("result too large");
      return false;
    }
    size_t needed = size + extra;
    if (needed <= capacity) {
      return true;
    }
    size_t new_capacity = capacity ? capacity : 256;
    while (new_capacity < needed) {
      if (new_capacity > std::numeric_limits<size_t>::max() / 2) {
        new_capacity = needed;
        break;
      }
      new_capacity *= 2;
    }
    uint8_t *resized = static_cast<uint8_t *>(std::realloc(data, new_capacity));
    if (!resized) {
      fail("out of memory");
      return false;
    }
    data = resized;
    capacity = new_capacity;
    return true;
  }

  void u8(uint8_t value) {
    if (reserve(1)) {
      data[size++] = value;
    }
  }

  void u16(uint16_t value) {
    if (reserve(2)) {
      data[size++] = static_cast<uint8_t>(value & 0xFF);
      data[size++] = static_cast<uint8_t>((value >> 8) & 0xFF);
    }
  }

  void u32(uint32_t value) {
    if (reserve(4)) {
      data[size++] = static_cast<uint8_t>(value & 0xFF);
      data[size++] = static_cast<uint8_t>((value >> 8) & 0xFF);
      data[size++] = static_cast<uint8_t>((value >> 16) & 0xFF);
      data[size++] = static_cast<uint8_t>((value >> 24) & 0xFF);
    }
  }

  void u64(uint64_t value) {
    if (reserve(8)) {
      for (int i = 0; i < 8; i++) {
        data[size++] = static_cast<uint8_t>((value >> (8 * i)) & 0xFF);
      }
    }
  }

  void i32(int32_t value) {
    u32(static_cast<uint32_t>(value));
  }

  void i64(int64_t value) {
    u64(static_cast<uint64_t>(value));
  }

  void f32(float value) {
    uint32_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    u32(bits);
  }

  void f64(double value) {
    uint64_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    u64(bits);
  }

  void bytes(const void *source, size_t length) {
    if (length == 0) {
      return;
    }
    if (reserve(length)) {
      std::memcpy(data + size, source, length);
      size += length;
    }
  }

  void str(const char *source, size_t length) {
    if (length > 0xFFFFFFFFu) {
      fail("string too long");
      return;
    }
    u32(static_cast<uint32_t>(length));
    bytes(source, length);
  }

  void str(const std::string &value) {
    str(value.data(), value.size());
  }

  void patch_u32(size_t offset, uint32_t value) {
    if (failed || offset + 4 > size) {
      return;
    }
    data[offset] = static_cast<uint8_t>(value & 0xFF);
    data[offset + 1] = static_cast<uint8_t>((value >> 8) & 0xFF);
    data[offset + 2] = static_cast<uint8_t>((value >> 16) & 0xFF);
    data[offset + 3] = static_cast<uint8_t>((value >> 24) & 0xFF);
  }
};

struct Reader {
  const uint8_t *data;
  size_t length;
  size_t position = 0;
  bool ok = true;

  Reader(const uint8_t *data, size_t length) : data(data), length(length) {}

  bool need(size_t count) {
    if (!ok || position > length || count > length - position) {
      ok = false;
      return false;
    }
    return true;
  }

  uint8_t u8() {
    if (!need(1)) {
      return 0;
    }
    return data[position++];
  }

  uint16_t u16() {
    if (!need(2)) {
      return 0;
    }
    uint16_t value = static_cast<uint16_t>(data[position]) |
                     static_cast<uint16_t>(static_cast<uint16_t>(data[position + 1]) << 8);
    position += 2;
    return value;
  }

  uint32_t u32() {
    if (!need(4)) {
      return 0;
    }
    uint32_t value = static_cast<uint32_t>(data[position]) |
                     (static_cast<uint32_t>(data[position + 1]) << 8) |
                     (static_cast<uint32_t>(data[position + 2]) << 16) |
                     (static_cast<uint32_t>(data[position + 3]) << 24);
    position += 4;
    return value;
  }

  uint64_t u64() {
    if (!need(8)) {
      return 0;
    }
    uint64_t value = 0;
    for (int i = 0; i < 8; i++) {
      value |= static_cast<uint64_t>(data[position + i]) << (8 * i);
    }
    position += 8;
    return value;
  }

  int32_t i32() {
    return static_cast<int32_t>(u32());
  }

  int64_t i64() {
    return static_cast<int64_t>(u64());
  }

  float f32() {
    uint32_t bits = u32();
    float value = 0;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
  }

  double f64() {
    uint64_t bits = u64();
    double value = 0;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
  }

  const uint8_t *bytes(size_t count) {
    if (!need(count)) {
      return nullptr;
    }
    const uint8_t *result = data + position;
    position += count;
    return result;
  }
};

// ============================================================================
// Result serialization
// ============================================================================

constexpr size_t RESULT_HEADER_SIZE = 28;
constexpr size_t RESULT_ROW_COUNT_OFFSET = 16;

template <typename T>
T load_value(void *data, idx_t index) {
  T value{};
  std::memcpy(&value, static_cast<uint8_t *>(data) + index * sizeof(T), sizeof(T));
  return value;
}

void write_string_value(Buffer &out, duckdb_vector vector, idx_t row, uint8_t tag) {
  auto *strings = static_cast<duckdb_string_t *>(duckdb_vector_get_data(vector));
  if (!strings) {
    out.fail("missing string data");
    return;
  }
  uint32_t length = duckdb_string_t_length(strings[row]);
  const char *pointer = duckdb_string_t_data(&strings[row]);
  if (length > 0 && !pointer) {
    out.fail("missing string payload");
    return;
  }
  out.u8(tag);
  out.u32(length);
  out.bytes(pointer, length);
}

void write_value(Buffer &out, duckdb_vector vector, idx_t row, duckdb_logical_type type) {
  if (out.failed) {
    return;
  }
  if (!vector || !type) {
    out.fail("null vector or logical type");
    return;
  }

  uint64_t *validity = duckdb_vector_get_validity(vector);
  if (validity && !duckdb_validity_row_is_valid(validity, row)) {
    out.u8(DUCKDB_KMP_CELL_NULL);
    return;
  }

  duckdb_type type_id = duckdb_get_type_id(type);
  void *data = duckdb_vector_get_data(vector);
  // STRUCT/ARRAY/UNION vectors keep their payload in child vectors and have
  // no data buffer of their own; LIST/MAP store their entries in the main
  // buffer like flat vectors.
  const bool needs_data =
      type_id != DUCKDB_TYPE_STRUCT && type_id != DUCKDB_TYPE_ARRAY && type_id != DUCKDB_TYPE_UNION;
  if (needs_data && !data) {
    out.fail("missing vector data");
    return;
  }

  switch (type_id) {
  case DUCKDB_TYPE_BOOLEAN: {
    uint8_t value = load_value<uint8_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_BOOL);
    out.u8(value != 0 ? 1 : 0);
    return;
  }
  case DUCKDB_TYPE_TINYINT: {
    int8_t value = load_value<int8_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TINYINT);
    out.u8(static_cast<uint8_t>(value));
    return;
  }
  case DUCKDB_TYPE_SMALLINT: {
    int16_t value = load_value<int16_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_SMALLINT);
    out.u16(static_cast<uint16_t>(value));
    return;
  }
  case DUCKDB_TYPE_INTEGER: {
    int32_t value = load_value<int32_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_INTEGER);
    out.i32(value);
    return;
  }
  case DUCKDB_TYPE_BIGINT: {
    int64_t value = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_BIGINT);
    out.i64(value);
    return;
  }
  case DUCKDB_TYPE_UTINYINT: {
    uint8_t value = load_value<uint8_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_UTINYINT);
    out.u8(value);
    return;
  }
  case DUCKDB_TYPE_USMALLINT: {
    uint16_t value = load_value<uint16_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_USMALLINT);
    out.u16(value);
    return;
  }
  case DUCKDB_TYPE_UINTEGER: {
    uint32_t value = load_value<uint32_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_UINTEGER);
    out.u32(value);
    return;
  }
  case DUCKDB_TYPE_UBIGINT: {
    uint64_t value = load_value<uint64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_UBIGINT);
    out.u64(value);
    return;
  }
  case DUCKDB_TYPE_FLOAT: {
    float value = load_value<float>(data, row);
    out.u8(DUCKDB_KMP_CELL_FLOAT);
    out.f32(value);
    return;
  }
  case DUCKDB_TYPE_DOUBLE: {
    double value = load_value<double>(data, row);
    out.u8(DUCKDB_KMP_CELL_DOUBLE);
    out.f64(value);
    return;
  }
  case DUCKDB_TYPE_HUGEINT: {
    duckdb_hugeint value = load_value<duckdb_hugeint>(data, row);
    out.u8(DUCKDB_KMP_CELL_HUGEINT);
    out.u64(value.lower);
    out.i64(value.upper);
    return;
  }
  case DUCKDB_TYPE_UHUGEINT: {
    duckdb_uhugeint value = load_value<duckdb_uhugeint>(data, row);
    out.u8(DUCKDB_KMP_CELL_UHUGEINT);
    out.u64(value.lower);
    out.u64(value.upper);
    return;
  }
  case DUCKDB_TYPE_DECIMAL: {
    uint8_t width = duckdb_decimal_width(type);
    uint8_t scale = duckdb_decimal_scale(type);
    duckdb_type internal = duckdb_decimal_internal_type(type);
    duckdb_hugeint value{};
    switch (internal) {
    case DUCKDB_TYPE_SMALLINT: {
      int16_t raw = load_value<int16_t>(data, row);
      value.lower = static_cast<uint64_t>(static_cast<int64_t>(raw));
      value.upper = raw < 0 ? -1 : 0;
      break;
    }
    case DUCKDB_TYPE_INTEGER: {
      int32_t raw = load_value<int32_t>(data, row);
      value.lower = static_cast<uint64_t>(static_cast<int64_t>(raw));
      value.upper = raw < 0 ? -1 : 0;
      break;
    }
    case DUCKDB_TYPE_BIGINT: {
      int64_t raw = load_value<int64_t>(data, row);
      value.lower = static_cast<uint64_t>(raw);
      value.upper = raw < 0 ? -1 : 0;
      break;
    }
    case DUCKDB_TYPE_HUGEINT: {
      value = load_value<duckdb_hugeint>(data, row);
      break;
    }
    default:
      out.fail("unsupported decimal storage type");
      return;
    }
    out.u8(DUCKDB_KMP_CELL_DECIMAL);
    out.u8(width);
    out.u8(scale);
    out.u64(value.lower);
    out.i64(value.upper);
    return;
  }
  case DUCKDB_TYPE_VARCHAR: {
    write_string_value(out, vector, row, DUCKDB_KMP_CELL_VARCHAR);
    return;
  }
  case DUCKDB_TYPE_BLOB: {
    write_string_value(out, vector, row, DUCKDB_KMP_CELL_BLOB);
    return;
  }
  case DUCKDB_TYPE_DATE: {
    int32_t days = load_value<int32_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_DATE);
    out.i32(days);
    return;
  }
  case DUCKDB_TYPE_TIME: {
    int64_t micros = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIME);
    out.i64(micros);
    return;
  }
  case DUCKDB_TYPE_TIMESTAMP: {
    int64_t micros = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIMESTAMP);
    out.i64(micros);
    return;
  }
  case DUCKDB_TYPE_TIMESTAMP_S: {
    int64_t seconds = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIMESTAMP_S);
    out.i64(seconds);
    return;
  }
  case DUCKDB_TYPE_TIMESTAMP_MS: {
    int64_t millis = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIMESTAMP_MS);
    out.i64(millis);
    return;
  }
  case DUCKDB_TYPE_TIMESTAMP_NS: {
    int64_t nanos = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIMESTAMP_NS);
    out.i64(nanos);
    return;
  }
  case DUCKDB_TYPE_TIMESTAMP_TZ: {
    int64_t micros = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIMESTAMP_TZ);
    out.i64(micros);
    return;
  }
  case DUCKDB_TYPE_TIMESTAMP_TZ_NS: {
    int64_t nanos = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIMESTAMP_TZ_NS);
    out.i64(nanos);
    return;
  }
  case DUCKDB_TYPE_TIME_NS: {
    int64_t nanos = load_value<int64_t>(data, row);
    out.u8(DUCKDB_KMP_CELL_TIME_NS);
    out.i64(nanos);
    return;
  }
  case DUCKDB_TYPE_TIME_TZ: {
    uint64_t bits = load_value<uint64_t>(data, row);
    duckdb_time_tz time_tz{};
    time_tz.bits = bits;
    duckdb_time_tz_struct decomposed = duckdb_from_time_tz(time_tz);
    int64_t micros = (static_cast<int64_t>(decomposed.time.hour) * 3600 +
                      static_cast<int64_t>(decomposed.time.min) * 60 +
                      static_cast<int64_t>(decomposed.time.sec)) *
                         1000000 +
                     static_cast<int64_t>(decomposed.time.micros);
    out.u8(DUCKDB_KMP_CELL_TIME_TZ);
    out.i64(micros);
    out.i32(decomposed.offset);
    return;
  }
  case DUCKDB_TYPE_INTERVAL: {
    duckdb_interval value = load_value<duckdb_interval>(data, row);
    out.u8(DUCKDB_KMP_CELL_INTERVAL);
    out.i32(value.months);
    out.i32(value.days);
    out.i64(value.micros);
    return;
  }
  case DUCKDB_TYPE_UUID: {
    duckdb_hugeint raw = load_value<duckdb_hugeint>(data, row);
    uint64_t most_significant = static_cast<uint64_t>(raw.upper) ^ 0x8000000000000000ULL;
    out.u8(DUCKDB_KMP_CELL_UUID);
    out.u64(most_significant);
    out.u64(raw.lower);
    return;
  }
  case DUCKDB_TYPE_ENUM: {
    duckdb_type internal = duckdb_enum_internal_type(type);
    uint64_t index = 0;
    switch (internal) {
    case DUCKDB_TYPE_UTINYINT:
      index = load_value<uint8_t>(data, row);
      break;
    case DUCKDB_TYPE_USMALLINT:
      index = load_value<uint16_t>(data, row);
      break;
    case DUCKDB_TYPE_UINTEGER:
      index = load_value<uint32_t>(data, row);
      break;
    default:
      out.fail("unsupported enum storage type");
      return;
    }
    char *label = duckdb_enum_dictionary_value(type, index);
    if (!label) {
      out.fail("invalid enum value");
      return;
    }
    out.u8(DUCKDB_KMP_CELL_ENUM);
    out.str(label, std::strlen(label));
    duckdb_free(label);
    return;
  }
  case DUCKDB_TYPE_BIT: {
    write_string_value(out, vector, row, DUCKDB_KMP_CELL_BIT);
    return;
  }
  case DUCKDB_TYPE_BIGNUM: {
    auto *strings = static_cast<duckdb_string_t *>(duckdb_vector_get_data(vector));
    if (!strings) {
      out.fail("missing bignum data");
      return;
    }
    uint32_t length = duckdb_string_t_length(strings[row]);
    const uint8_t *raw =
        reinterpret_cast<const uint8_t *>(duckdb_string_t_data(&strings[row]));
    if (length < 4 || !raw) {
      out.fail("invalid bignum payload");
      return;
    }
    bool negative = (raw[0] & 0x80) == 0;
    uint32_t magnitude_length = length - 3;
    out.u8(DUCKDB_KMP_CELL_BIGNUM);
    out.u8(negative ? 1 : 0);
    out.u32(magnitude_length);
    if (negative) {
      for (uint32_t i = 0; i < magnitude_length; i++) {
        out.u8(static_cast<uint8_t>(~raw[3 + i]));
      }
    } else {
      out.bytes(raw + 3, magnitude_length);
    }
    return;
  }
  case DUCKDB_TYPE_GEOMETRY: {
    write_string_value(out, vector, row, DUCKDB_KMP_CELL_GEOMETRY);
    return;
  }
  case DUCKDB_TYPE_LIST: {
    duckdb_logical_type child_type = duckdb_list_type_child_type(type);
    duckdb_vector child = duckdb_list_vector_get_child(vector);
    auto entries = static_cast<duckdb_list_entry *>(data);
    duckdb_list_entry entry = entries[row];
    if (entry.length > 0xFFFFFFFFu) {
      out.fail("list too large");
    } else {
      out.u8(DUCKDB_KMP_CELL_LIST);
      out.u32(static_cast<uint32_t>(entry.length));
      for (idx_t i = 0; i < entry.length && !out.failed; i++) {
        write_value(out, child, entry.offset + i, child_type);
      }
    }
    if (child_type) {
      duckdb_destroy_logical_type(&child_type);
    }
    return;
  }
  case DUCKDB_TYPE_ARRAY: {
    duckdb_logical_type child_type = duckdb_array_type_child_type(type);
    duckdb_vector child = duckdb_array_vector_get_child(vector);
    idx_t array_size = duckdb_array_type_array_size(type);
    if (array_size > 0xFFFFFFFFu) {
      out.fail("array too large");
    } else {
      out.u8(DUCKDB_KMP_CELL_ARRAY);
      out.u32(static_cast<uint32_t>(array_size));
      for (idx_t i = 0; i < array_size && !out.failed; i++) {
        write_value(out, child, row * array_size + i, child_type);
      }
    }
    if (child_type) {
      duckdb_destroy_logical_type(&child_type);
    }
    return;
  }
  case DUCKDB_TYPE_STRUCT: {
    idx_t child_count = duckdb_struct_type_child_count(type);
    if (child_count > 0xFFFFFFFFu) {
      out.fail("struct too large");
      return;
    }
    out.u8(DUCKDB_KMP_CELL_STRUCT);
    out.u32(static_cast<uint32_t>(child_count));
    for (idx_t i = 0; i < child_count && !out.failed; i++) {
      char *name = duckdb_struct_type_child_name(type, i);
      duckdb_logical_type child_type = duckdb_struct_type_child_type(type, i);
      duckdb_vector child = duckdb_struct_vector_get_child(vector, i);
      std::string field_name = std_string(name);
      if (name) {
        duckdb_free(name);
      }
      out.str(field_name);
      write_value(out, child, row, child_type);
      if (child_type) {
        duckdb_destroy_logical_type(&child_type);
      }
    }
    return;
  }
  case DUCKDB_TYPE_MAP: {
    duckdb_logical_type key_type = duckdb_map_type_key_type(type);
    duckdb_logical_type value_type = duckdb_map_type_value_type(type);
    duckdb_vector entries = duckdb_list_vector_get_child(vector);
    duckdb_vector key_vector = duckdb_struct_vector_get_child(entries, 0);
    duckdb_vector value_vector = duckdb_struct_vector_get_child(entries, 1);
    auto list_entries = static_cast<duckdb_list_entry *>(data);
    duckdb_list_entry entry = list_entries[row];
    if (entry.length > 0xFFFFFFFFu) {
      out.fail("map too large");
    } else {
      out.u8(DUCKDB_KMP_CELL_MAP);
      out.u32(static_cast<uint32_t>(entry.length));
      for (idx_t i = 0; i < entry.length && !out.failed; i++) {
        idx_t index = entry.offset + i;
        write_value(out, key_vector, index, key_type);
        write_value(out, value_vector, index, value_type);
      }
    }
    if (key_type) {
      duckdb_destroy_logical_type(&key_type);
    }
    if (value_type) {
      duckdb_destroy_logical_type(&value_type);
    }
    return;
  }
  case DUCKDB_TYPE_UNION: {
    duckdb_vector tag_vector = duckdb_struct_vector_get_child(vector, 0);
    void *tag_data = tag_vector ? duckdb_vector_get_data(tag_vector) : nullptr;
    if (!tag_data) {
      out.fail("missing union tag data");
      return;
    }
    uint8_t tag = load_value<uint8_t>(tag_data, row);
    idx_t member_count = duckdb_union_type_member_count(type);
    if (tag >= member_count) {
      out.fail("invalid union tag");
      return;
    }
    char *member_name = duckdb_union_type_member_name(type, tag);
    duckdb_logical_type member_type = duckdb_union_type_member_type(type, tag);
    duckdb_vector member_vector = duckdb_struct_vector_get_child(vector, tag + 1);
    out.u8(DUCKDB_KMP_CELL_UNION);
    out.u8(tag);
    out.str(std_string(member_name));
    if (member_name) {
      duckdb_free(member_name);
    }
    write_value(out, member_vector, row, member_type);
    if (member_type) {
      duckdb_destroy_logical_type(&member_type);
    }
    return;
  }
  case DUCKDB_TYPE_SQLNULL: {
    out.u8(DUCKDB_KMP_CELL_NULL);
    return;
  }
  default:
    out.fail("unsupported DuckDB result type " + std::to_string(static_cast<int>(type_id)));
    return;
  }
}

uint8_t *serialize_result(duckdb_result &result, int64_t *out_size, std::string &error) {
  duckdb_result_type result_type = duckdb_result_return_type(result);
  idx_t column_count = duckdb_column_count(&result);
  idx_t rows_changed = duckdb_rows_changed(&result);

  uint32_t wire_result_type = DUCKDB_KMP_RESULT_NOTHING;
  switch (result_type) {
  case DUCKDB_RESULT_TYPE_QUERY_RESULT:
    wire_result_type = DUCKDB_KMP_RESULT_QUERY;
    break;
  case DUCKDB_RESULT_TYPE_CHANGED_ROWS:
    wire_result_type = DUCKDB_KMP_RESULT_CHANGED_ROWS;
    break;
  case DUCKDB_RESULT_TYPE_NOTHING:
  case DUCKDB_RESULT_TYPE_INVALID:
  default:
    wire_result_type = DUCKDB_KMP_RESULT_NOTHING;
    break;
  }

  if (column_count > 0xFFFFFFFFu) {
    error = "too many result columns";
    return nullptr;
  }

  Buffer out;
  out.u32(DUCKDB_KMP_RESULT_MAGIC);
  out.u32(DUCKDB_KMP_RESULT_VERSION);
  out.u32(wire_result_type);
  out.u32(static_cast<uint32_t>(column_count));
  out.u32(0);
  out.u64(static_cast<uint64_t>(rows_changed));

  std::vector<duckdb_logical_type> logical_types(column_count, nullptr);
  for (idx_t col = 0; col < column_count && !out.failed; col++) {
    const char *name = duckdb_column_name(&result, col);
    duckdb_type column_type = duckdb_column_type(&result, col);
    out.str(std_string(name));
    out.u32(static_cast<uint32_t>(column_type));
    logical_types[col] = duckdb_column_logical_type(&result, col);
    if (!logical_types[col]) {
      out.fail("missing column logical type");
    }
  }

  uint64_t total_rows = 0;
  if (wire_result_type == DUCKDB_KMP_RESULT_QUERY && !out.failed) {
    for (;;) {
      duckdb_data_chunk chunk = duckdb_fetch_chunk(result);
      if (!chunk) {
        break;
      }
      idx_t row_count = duckdb_data_chunk_get_size(chunk);
      idx_t chunk_columns = duckdb_data_chunk_get_column_count(chunk);
      if (chunk_columns != column_count) {
        out.fail("unexpected result chunk column count");
      } else if (!out.failed) {
        for (idx_t row = 0; row < row_count && !out.failed; row++) {
          for (idx_t col = 0; col < column_count && !out.failed; col++) {
            duckdb_vector vector = duckdb_data_chunk_get_vector(chunk, col);
            write_value(out, vector, row, logical_types[col]);
          }
        }
      }
      duckdb_destroy_data_chunk(&chunk);
      if (out.failed) {
        break;
      }
      total_rows += row_count;
      if (total_rows > 0xFFFFFFFFull) {
        out.fail("result too large");
        break;
      }
    }
  }

  for (idx_t col = 0; col < column_count; col++) {
    if (logical_types[col]) {
      duckdb_destroy_logical_type(&logical_types[col]);
    }
  }

  if (out.failed) {
    error = out.error;
    return nullptr;
  }
  out.patch_u32(RESULT_ROW_COUNT_OFFSET, static_cast<uint32_t>(total_rows));
  if (out_size) {
    *out_size = static_cast<int64_t>(out.size);
  }
  uint8_t *result_buffer = out.data;
  out.data = nullptr;
  out.size = 0;
  out.capacity = 0;
  return result_buffer;
}

// ============================================================================
// Encoded value -> duckdb_value
// ============================================================================

struct CreatedValue {
  duckdb_value value = nullptr;
  bool is_null = false;

  CreatedValue() = default;
  CreatedValue(const CreatedValue &) = delete;
  CreatedValue &operator=(const CreatedValue &) = delete;

  ~CreatedValue() {
    if (value) {
      duckdb_destroy_value(&value);
    }
  }
};

bool build_value(const uint8_t *data, int32_t data_len, CreatedValue &out, std::string &error) {
  if (!data || data_len <= 0) {
    error = "empty value encoding";
    return false;
  }
  Reader reader(data, static_cast<size_t>(data_len));
  uint8_t tag = reader.u8();
  if (!reader.ok) {
    error = "invalid value encoding";
    return false;
  }
  switch (tag) {
  case DUCKDB_KMP_CELL_NULL:
    out.is_null = true;
    break;
  case DUCKDB_KMP_CELL_BOOL: {
    uint8_t value = reader.u8();
    if (reader.ok) {
      out.value = duckdb_create_bool(value != 0);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TINYINT: {
    int8_t value = static_cast<int8_t>(reader.u8());
    if (reader.ok) {
      out.value = duckdb_create_int8(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_SMALLINT: {
    int16_t value = static_cast<int16_t>(reader.u16());
    if (reader.ok) {
      out.value = duckdb_create_int16(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_INTEGER: {
    int32_t value = reader.i32();
    if (reader.ok) {
      out.value = duckdb_create_int32(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_BIGINT: {
    int64_t value = reader.i64();
    if (reader.ok) {
      out.value = duckdb_create_int64(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_UTINYINT: {
    uint8_t value = reader.u8();
    if (reader.ok) {
      out.value = duckdb_create_uint8(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_USMALLINT: {
    uint16_t value = reader.u16();
    if (reader.ok) {
      out.value = duckdb_create_uint16(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_UINTEGER: {
    uint32_t value = reader.u32();
    if (reader.ok) {
      out.value = duckdb_create_uint32(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_UBIGINT: {
    uint64_t value = reader.u64();
    if (reader.ok) {
      out.value = duckdb_create_uint64(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_FLOAT: {
    float value = reader.f32();
    if (reader.ok) {
      out.value = duckdb_create_float(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_DOUBLE: {
    double value = reader.f64();
    if (reader.ok) {
      out.value = duckdb_create_double(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_HUGEINT: {
    uint64_t lower = reader.u64();
    int64_t upper = reader.i64();
    if (reader.ok) {
      duckdb_hugeint value{lower, upper};
      out.value = duckdb_create_hugeint(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_UHUGEINT: {
    uint64_t lower = reader.u64();
    uint64_t upper = reader.u64();
    if (reader.ok) {
      duckdb_uhugeint value{lower, upper};
      out.value = duckdb_create_uhugeint(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_DECIMAL: {
    uint8_t width = reader.u8();
    uint8_t scale = reader.u8();
    uint64_t lower = reader.u64();
    int64_t upper = reader.i64();
    if (reader.ok) {
      duckdb_decimal value{width, scale, {lower, upper}};
      out.value = duckdb_create_decimal(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_VARCHAR: {
    uint32_t length = reader.u32();
    const uint8_t *bytes = reader.bytes(length);
    if (reader.ok) {
      out.value = duckdb_create_varchar_length(reinterpret_cast<const char *>(bytes), length);
    }
    break;
  }
  case DUCKDB_KMP_CELL_BLOB: {
    uint32_t length = reader.u32();
    const uint8_t *bytes = reader.bytes(length);
    if (reader.ok) {
      out.value = duckdb_create_blob(bytes, length);
    }
    break;
  }
  case DUCKDB_KMP_CELL_DATE: {
    int32_t days = reader.i32();
    if (reader.ok) {
      duckdb_date value{days};
      out.value = duckdb_create_date(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIME: {
    int64_t micros = reader.i64();
    if (reader.ok) {
      duckdb_time value{micros};
      out.value = duckdb_create_time(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIMESTAMP: {
    int64_t micros = reader.i64();
    if (reader.ok) {
      duckdb_timestamp value{micros};
      out.value = duckdb_create_timestamp(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_INTERVAL: {
    int32_t months = reader.i32();
    int32_t days = reader.i32();
    int64_t micros = reader.i64();
    if (reader.ok) {
      duckdb_interval value{months, days, micros};
      out.value = duckdb_create_interval(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIMESTAMP_S: {
    int64_t seconds = reader.i64();
    if (reader.ok) {
      duckdb_timestamp_s value{seconds};
      out.value = duckdb_create_timestamp_s(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIMESTAMP_MS: {
    int64_t millis = reader.i64();
    if (reader.ok) {
      duckdb_timestamp_ms value{millis};
      out.value = duckdb_create_timestamp_ms(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIMESTAMP_NS: {
    int64_t nanos = reader.i64();
    if (reader.ok) {
      duckdb_timestamp_ns value{nanos};
      out.value = duckdb_create_timestamp_ns(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIMESTAMP_TZ: {
    int64_t micros = reader.i64();
    if (reader.ok) {
      duckdb_timestamp value{micros};
      out.value = duckdb_create_timestamp_tz(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIMESTAMP_TZ_NS: {
    int64_t nanos = reader.i64();
    if (reader.ok) {
      duckdb_timestamp_ns value{nanos};
      out.value = duckdb_create_timestamp_tz_ns(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIME_TZ: {
    int64_t micros = reader.i64();
    int32_t offset = reader.i32();
    if (reader.ok) {
      duckdb_time_tz value = duckdb_create_time_tz(micros, offset);
      out.value = duckdb_create_time_tz_value(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_TIME_NS: {
    int64_t nanos = reader.i64();
    if (reader.ok) {
      duckdb_time_ns value{nanos};
      out.value = duckdb_create_time_ns(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_UUID: {
    uint64_t most_significant = reader.u64();
    uint64_t least_significant = reader.u64();
    if (reader.ok) {
      duckdb_uhugeint value{least_significant, most_significant};
      out.value = duckdb_create_uuid(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_BIT: {
    uint32_t length = reader.u32();
    const uint8_t *bytes = reader.bytes(length);
    if (reader.ok) {
      duckdb_bit value{const_cast<uint8_t *>(bytes), length};
      out.value = duckdb_create_bit(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_BIGNUM: {
    uint8_t negative = reader.u8();
    uint32_t length = reader.u32();
    const uint8_t *bytes = reader.bytes(length);
    if (reader.ok) {
      duckdb_bignum value{const_cast<uint8_t *>(bytes), length, negative != 0};
      out.value = duckdb_create_bignum(value);
    }
    break;
  }
  case DUCKDB_KMP_CELL_GEOMETRY:
    error = "binding GEOMETRY values is not supported";
    return false;
  case DUCKDB_KMP_CELL_ENUM:
    error = "binding ENUM values is not supported";
    return false;
  case DUCKDB_KMP_CELL_LIST:
  case DUCKDB_KMP_CELL_ARRAY:
  case DUCKDB_KMP_CELL_STRUCT:
  case DUCKDB_KMP_CELL_MAP:
  case DUCKDB_KMP_CELL_UNION:
    error = "binding nested values is not supported";
    return false;
  default:
    error = "unknown value tag " + std::to_string(static_cast<int>(tag));
    return false;
  }

  if (!reader.ok) {
    error = "invalid value encoding";
    return false;
  }
  if (reader.position != reader.length) {
    error = "unexpected trailing bytes in value encoding";
    return false;
  }
  if (!out.is_null && !out.value) {
    error = "failed to create DuckDB value";
    return false;
  }
  return true;
}

std::string appender_error_message(duckdb_appender appender) {
  std::string message;
  if (appender) {
    duckdb_error_data error_data = duckdb_appender_error_data(appender);
    if (error_data) {
      const char *text = duckdb_error_data_message(error_data);
      if (text) {
        message = text;
      }
      duckdb_destroy_error_data(&error_data);
    }
  }
  if (message.empty()) {
    message = "appender error";
  }
  return message;
}

} // namespace

extern "C" {

const char *duckdb_kmp_library_version(void) {
  return duckdb_library_version();
}

int32_t duckdb_kmp_open(const char *path, int32_t path_len,
                        const uint8_t *config, int32_t config_len,
                        duckdb_kmp_database *out_database,
                        char *err, int32_t err_len) {
  if (!out_database) {
    copy_error(err, err_len, "out_database is NULL");
    return -1;
  }
  *out_database = nullptr;

  if (ensure_static_extensions() != 0) {
    copy_error(err, err_len, "failed to register statically linked DuckDB extensions");
    return -1;
  }

  duckdb_config duckdb_cfg = nullptr;
  if (config && config_len > 0) {
    if (duckdb_create_config(&duckdb_cfg) != DuckDBSuccess) {
      copy_error(err, err_len, "failed to create DuckDB config");
      return -1;
    }
    Reader reader(config, static_cast<size_t>(config_len));
    uint32_t count = reader.u32();
    for (uint32_t i = 0; i < count && reader.ok; i++) {
      uint32_t name_len = reader.u32();
      const uint8_t *name_bytes = reader.bytes(name_len);
      if (!reader.ok) {
        break;
      }
      std::string name(reinterpret_cast<const char *>(name_bytes), name_len);
      uint32_t value_len = reader.u32();
      const uint8_t *value_bytes = reader.bytes(value_len);
      if (!reader.ok) {
        break;
      }
      std::string value(reinterpret_cast<const char *>(value_bytes), value_len);
      if (duckdb_set_config(duckdb_cfg, name.c_str(), value.c_str()) != DuckDBSuccess) {
        duckdb_destroy_config(&duckdb_cfg);
        copy_error(err, err_len, "invalid configuration option '" + name + "'");
        return -1;
      }
    }
    if (!reader.ok || reader.position != reader.length) {
      duckdb_destroy_config(&duckdb_cfg);
      copy_error(err, err_len, "invalid config encoding");
      return -1;
    }
  }

  std::string path_storage;
  const char *path_c = nullptr;
  if (path && path_len > 0) {
    path_storage.assign(path, static_cast<size_t>(path_len));
    path_c = path_storage.c_str();
  }

  duckdb_database database = nullptr;
  char *open_error = nullptr;
  duckdb_state state = duckdb_open_ext(path_c, &database, duckdb_cfg, &open_error);
  if (duckdb_cfg) {
    duckdb_destroy_config(&duckdb_cfg);
  }
  if (state == DuckDBError) {
    std::string message = open_error ? std::string(open_error) : std::string("failed to open database");
    if (open_error) {
      duckdb_free(open_error);
    }
    copy_error(err, err_len, message);
    return -1;
  }
  if (open_error) {
    duckdb_free(open_error);
  }

  KmpDatabase *wrapper = new (std::nothrow) KmpDatabase();
  if (!wrapper) {
    duckdb_close(&database);
    copy_error(err, err_len, "out of memory");
    return -1;
  }
  wrapper->database = database;
  *out_database = wrapper;
  return 0;
}

void duckdb_kmp_close(duckdb_kmp_database database) {
  if (!database) {
    return;
  }
  auto *wrapper = static_cast<KmpDatabase *>(database);
  if (wrapper->database) {
    duckdb_close(&wrapper->database);
  }
  delete wrapper;
}

int32_t duckdb_kmp_connect(duckdb_kmp_database database,
                           duckdb_kmp_connection *out_connection,
                           char *err, int32_t err_len) {
  if (!database || !out_connection) {
    copy_error(err, err_len, "database or out_connection is NULL");
    return -1;
  }
  *out_connection = nullptr;
  auto *db_wrapper = static_cast<KmpDatabase *>(database);
  duckdb_connection connection = nullptr;
  if (duckdb_connect(db_wrapper->database, &connection) == DuckDBError) {
    copy_error(err, err_len, "failed to connect to database");
    return -1;
  }
  KmpConnection *wrapper = new (std::nothrow) KmpConnection();
  if (!wrapper) {
    duckdb_disconnect(&connection);
    copy_error(err, err_len, "out of memory");
    return -1;
  }
  wrapper->connection = connection;
  *out_connection = wrapper;
  return 0;
}

void duckdb_kmp_disconnect(duckdb_kmp_connection connection) {
  if (!connection) {
    return;
  }
  auto *wrapper = static_cast<KmpConnection *>(connection);
  if (wrapper->connection) {
    duckdb_disconnect(&wrapper->connection);
  }
  delete wrapper;
}

void duckdb_kmp_interrupt(duckdb_kmp_connection connection) {
  if (!connection) {
    return;
  }
  auto *wrapper = static_cast<KmpConnection *>(connection);
  duckdb_interrupt(wrapper->connection);
}

uint8_t *duckdb_kmp_query(duckdb_kmp_connection connection,
                          const char *sql, int32_t sql_len,
                          int64_t *out_size,
                          char *err, int32_t err_len) {
  if (!connection || !sql || sql_len < 0) {
    copy_error(err, err_len, "invalid query arguments");
    return nullptr;
  }
  auto *wrapper = static_cast<KmpConnection *>(connection);
  std::string query(sql, static_cast<size_t>(sql_len));
  duckdb_result result{};
  if (duckdb_query(wrapper->connection, query.c_str(), &result) == DuckDBError) {
    const char *message = duckdb_result_error(&result);
    std::string error_message = message ? std::string(message) : std::string("query failed");
    duckdb_destroy_result(&result);
    copy_error(err, err_len, error_message);
    return nullptr;
  }
  std::string serialize_error;
  uint8_t *buffer = serialize_result(result, out_size, serialize_error);
  duckdb_destroy_result(&result);
  if (!buffer) {
    copy_error(err, err_len, serialize_error.empty() ? "failed to serialize query result" : serialize_error);
    return nullptr;
  }
  return buffer;
}

int32_t duckdb_kmp_prepare(duckdb_kmp_connection connection,
                           const char *sql, int32_t sql_len,
                           duckdb_kmp_prepared *out_prepared,
                           char *err, int32_t err_len) {
  if (!connection || !sql || sql_len < 0 || !out_prepared) {
    copy_error(err, err_len, "invalid prepare arguments");
    return -1;
  }
  *out_prepared = nullptr;
  auto *wrapper = static_cast<KmpConnection *>(connection);
  std::string query(sql, static_cast<size_t>(sql_len));
  duckdb_prepared_statement statement = nullptr;
  if (duckdb_prepare(wrapper->connection, query.c_str(), &statement) == DuckDBError) {
    const char *message = statement ? duckdb_prepare_error(statement) : nullptr;
    std::string error_message = message ? std::string(message) : std::string("failed to prepare statement");
    if (statement) {
      duckdb_destroy_prepare(&statement);
    }
    copy_error(err, err_len, error_message);
    return -1;
  }
  KmpPrepared *prepared_wrapper = new (std::nothrow) KmpPrepared();
  if (!prepared_wrapper) {
    duckdb_destroy_prepare(&statement);
    copy_error(err, err_len, "out of memory");
    return -1;
  }
  prepared_wrapper->statement = statement;
  *out_prepared = prepared_wrapper;
  return 0;
}

int32_t duckdb_kmp_prepared_parameter_count(duckdb_kmp_prepared prepared) {
  if (!prepared) {
    return 0;
  }
  auto *wrapper = static_cast<KmpPrepared *>(prepared);
  return static_cast<int32_t>(duckdb_nparams(wrapper->statement));
}

int32_t duckdb_kmp_clear_bindings(duckdb_kmp_prepared prepared,
                                  char *err, int32_t err_len) {
  if (!prepared) {
    copy_error(err, err_len, "prepared statement is NULL");
    return -1;
  }
  auto *wrapper = static_cast<KmpPrepared *>(prepared);
  if (duckdb_clear_bindings(wrapper->statement) == DuckDBError) {
    const char *message = duckdb_prepare_error(wrapper->statement);
    copy_error(err, err_len, message ? message : "failed to clear bindings");
    return -1;
  }
  return 0;
}

int32_t duckdb_kmp_bind_value(duckdb_kmp_prepared prepared, int32_t index,
                              const uint8_t *value, int32_t value_len,
                              char *err, int32_t err_len) {
  if (!prepared) {
    copy_error(err, err_len, "prepared statement is NULL");
    return -1;
  }
  auto *wrapper = static_cast<KmpPrepared *>(prepared);
  CreatedValue created;
  std::string error;
  if (!build_value(value, value_len, created, error)) {
    copy_error(err, err_len, error);
    return -1;
  }
  duckdb_state state;
  if (created.is_null) {
    state = duckdb_bind_null(wrapper->statement, static_cast<idx_t>(index));
  } else {
    state = duckdb_bind_value(wrapper->statement, static_cast<idx_t>(index), created.value);
  }
  if (state == DuckDBError) {
    const char *message = duckdb_prepare_error(wrapper->statement);
    copy_error(err, err_len, message ? message : "failed to bind parameter");
    return -1;
  }
  return 0;
}

uint8_t *duckdb_kmp_execute_prepared(duckdb_kmp_prepared prepared,
                                     int64_t *out_size,
                                     char *err, int32_t err_len) {
  if (!prepared) {
    copy_error(err, err_len, "prepared statement is NULL");
    return nullptr;
  }
  auto *wrapper = static_cast<KmpPrepared *>(prepared);
  duckdb_result result{};
  if (duckdb_execute_prepared(wrapper->statement, &result) == DuckDBError) {
    const char *message = duckdb_result_error(&result);
    std::string error_message = message ? std::string(message) : std::string("failed to execute prepared statement");
    duckdb_destroy_result(&result);
    copy_error(err, err_len, error_message);
    return nullptr;
  }
  std::string serialize_error;
  uint8_t *buffer = serialize_result(result, out_size, serialize_error);
  duckdb_destroy_result(&result);
  if (!buffer) {
    copy_error(err, err_len, serialize_error.empty() ? "failed to serialize query result" : serialize_error);
    return nullptr;
  }
  return buffer;
}

void duckdb_kmp_prepared_destroy(duckdb_kmp_prepared prepared) {
  if (!prepared) {
    return;
  }
  auto *wrapper = static_cast<KmpPrepared *>(prepared);
  if (wrapper->statement) {
    duckdb_destroy_prepare(&wrapper->statement);
  }
  delete wrapper;
}

int32_t duckdb_kmp_appender_create(duckdb_kmp_connection connection,
                                   const char *schema, int32_t schema_len,
                                   const char *table, int32_t table_len,
                                   duckdb_kmp_appender *out_appender,
                                   char *err, int32_t err_len) {
  if (!connection || !table || table_len <= 0 || !out_appender) {
    copy_error(err, err_len, "invalid appender arguments");
    return -1;
  }
  *out_appender = nullptr;
  auto *wrapper = static_cast<KmpConnection *>(connection);
  std::string schema_storage;
  const char *schema_c = nullptr;
  if (schema && schema_len > 0) {
    schema_storage.assign(schema, static_cast<size_t>(schema_len));
    schema_c = schema_storage.c_str();
  }
  std::string table_storage(table, static_cast<size_t>(table_len));
  duckdb_appender appender = nullptr;
  if (duckdb_appender_create(wrapper->connection, schema_c, table_storage.c_str(), &appender) ==
      DuckDBError) {
    std::string message;
    if (appender) {
      message = appender_error_message(appender);
      duckdb_appender_destroy(&appender);
    } else {
      message = "failed to create appender";
    }
    copy_error(err, err_len, message);
    return -1;
  }
  KmpAppender *appender_wrapper = new (std::nothrow) KmpAppender();
  if (!appender_wrapper) {
    duckdb_appender_destroy(&appender);
    copy_error(err, err_len, "out of memory");
    return -1;
  }
  appender_wrapper->appender = appender;
  *out_appender = appender_wrapper;
  return 0;
}

int32_t duckdb_kmp_append_value(duckdb_kmp_appender appender,
                                const uint8_t *value, int32_t value_len,
                                char *err, int32_t err_len) {
  if (!appender) {
    copy_error(err, err_len, "appender is NULL");
    return -1;
  }
  auto *wrapper = static_cast<KmpAppender *>(appender);
  CreatedValue created;
  std::string error;
  if (!build_value(value, value_len, created, error)) {
    copy_error(err, err_len, error);
    return -1;
  }
  duckdb_state state;
  if (created.is_null) {
    state = duckdb_append_null(wrapper->appender);
  } else {
    state = duckdb_append_value(wrapper->appender, created.value);
  }
  if (state == DuckDBError) {
    copy_error(err, err_len, appender_error_message(wrapper->appender));
    return -1;
  }
  return 0;
}

int32_t duckdb_kmp_append_default(duckdb_kmp_appender appender,
                                  char *err, int32_t err_len) {
  if (!appender) {
    copy_error(err, err_len, "appender is NULL");
    return -1;
  }
  auto *wrapper = static_cast<KmpAppender *>(appender);
  if (duckdb_append_default(wrapper->appender) == DuckDBError) {
    copy_error(err, err_len, appender_error_message(wrapper->appender));
    return -1;
  }
  return 0;
}

int32_t duckdb_kmp_appender_end_row(duckdb_kmp_appender appender,
                                    char *err, int32_t err_len) {
  if (!appender) {
    copy_error(err, err_len, "appender is NULL");
    return -1;
  }
  auto *wrapper = static_cast<KmpAppender *>(appender);
  if (duckdb_appender_end_row(wrapper->appender) == DuckDBError) {
    copy_error(err, err_len, appender_error_message(wrapper->appender));
    return -1;
  }
  return 0;
}

int32_t duckdb_kmp_appender_flush(duckdb_kmp_appender appender,
                                  char *err, int32_t err_len) {
  if (!appender) {
    copy_error(err, err_len, "appender is NULL");
    return -1;
  }
  auto *wrapper = static_cast<KmpAppender *>(appender);
  if (duckdb_appender_flush(wrapper->appender) == DuckDBError) {
    copy_error(err, err_len, appender_error_message(wrapper->appender));
    return -1;
  }
  return 0;
}

int32_t duckdb_kmp_appender_close(duckdb_kmp_appender appender,
                                  char *err, int32_t err_len) {
  if (!appender) {
    return 0;
  }
  auto *wrapper = static_cast<KmpAppender *>(appender);
  duckdb_appender raw = wrapper->appender;
  std::string message;
  bool failed = false;
  if (raw) {
    if (duckdb_appender_close(raw) == DuckDBError) {
      failed = true;
      message = appender_error_message(raw);
    }
    duckdb_appender_destroy(&raw);
  }
  delete wrapper;
  if (failed) {
    copy_error(err, err_len, message);
    return -1;
  }
  return 0;
}

int32_t duckdb_kmp_config_count(void) {
  size_t count = duckdb_config_count();
  if (count > 0x7FFFFFFFu) {
    return 0x7FFFFFFF;
  }
  return static_cast<int32_t>(count);
}

int32_t duckdb_kmp_config_flag(int32_t index,
                               const char **out_name,
                               const char **out_description) {
  if (index < 0) {
    return -1;
  }
  const char *name = nullptr;
  const char *description = nullptr;
  if (duckdb_get_config_flag(static_cast<size_t>(index), &name, &description) == DuckDBError) {
    return -1;
  }
  if (out_name) {
    *out_name = name;
  }
  if (out_description) {
    *out_description = description;
  }
  return 0;
}

void *duckdb_kmp_alloc(int32_t size) {
  if (size <= 0) {
    return nullptr;
  }
  return std::malloc(static_cast<size_t>(size));
}

void duckdb_kmp_free(void *ptr) {
  std::free(ptr);
}

void duckdb_kmp_copy_bytes(void *dst, const void *src, int32_t size) {
  if (dst != nullptr && src != nullptr && size > 0) {
    std::memcpy(dst, src, static_cast<size_t>(size));
  }
}

} // extern "C"
