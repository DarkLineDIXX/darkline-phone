/* SPDX-License-Identifier: GPL-3.0-only
 * Original in-memory SQLite host smoke. No files, network, user data or external extensions.
 */
#include <sqlite3.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
int main(void) {
    sqlite3 *db = NULL;
    sqlite3_stmt *stmt = NULL;
    assert(strcmp(sqlite3_libversion(), SQLITE_VERSION) == 0);
    assert(strcmp(sqlite3_sourceid(), SQLITE_SOURCE_ID) == 0);
    assert(sqlite3_open(":memory:", &db) == SQLITE_OK);
    assert(sqlite3_exec(db, "CREATE TABLE test_record(id INTEGER PRIMARY KEY, label TEXT UNIQUE NOT NULL); BEGIN", NULL, NULL, NULL) == SQLITE_OK);
    assert(sqlite3_prepare_v2(db, "INSERT INTO test_record VALUES(?1, ?2)", -1, &stmt, NULL) == SQLITE_OK);
    assert(sqlite3_bind_int(stmt, 1, 7) == SQLITE_OK);
    assert(sqlite3_bind_text(stmt, 2, "synthetic ' label", -1, SQLITE_STATIC) == SQLITE_OK);
    assert(sqlite3_step(stmt) == SQLITE_DONE);
    assert(sqlite3_finalize(stmt) == SQLITE_OK);
    assert(sqlite3_exec(db, "COMMIT; BEGIN; INSERT INTO test_record VALUES(8,'rollback marker'); ROLLBACK;", NULL, NULL, NULL) == SQLITE_OK);
    assert(sqlite3_prepare_v2(db, "SELECT id, label FROM test_record ORDER BY id", -1, &stmt, NULL) == SQLITE_OK);
    assert(sqlite3_step(stmt) == SQLITE_ROW);
    assert(sqlite3_column_int(stmt, 0) == 7);
    assert(strcmp((const char*)sqlite3_column_text(stmt, 1), "synthetic ' label") == 0);
    assert(sqlite3_step(stmt) == SQLITE_DONE);
    assert(sqlite3_finalize(stmt) == SQLITE_OK);
    assert(sqlite3_exec(db, "INSERT INTO test_record VALUES(9,'synthetic '' label')", NULL, NULL, NULL) == SQLITE_CONSTRAINT);
    assert(sqlite3_close(db) == SQLITE_OK);
    printf("SQLite %s host smoke PASS\nsource-id=%s\n", sqlite3_libversion(), sqlite3_sourceid());
    return 0;
}
