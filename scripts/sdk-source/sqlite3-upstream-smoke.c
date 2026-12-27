#include "sqlite3.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>
static void run(sqlite3 *db,const char *sql){assert(sqlite3_exec(db,sql,0,0,0)==SQLITE_OK);}
static int count(sqlite3 *db,const char *sql){sqlite3_stmt *s=0;assert(sqlite3_prepare_v2(db,sql,-1,&s,0)==SQLITE_OK);assert(sqlite3_step(s)==SQLITE_ROW);int n=sqlite3_column_int(s,0);assert(sqlite3_finalize(s)==SQLITE_OK);return n;}
int main(void){
 sqlite3 *db=0; sqlite3_stmt*s=0; assert(strcmp(sqlite3_libversion(),"3.55.0")==0); assert(SQLITE_VERSION_NUMBER==sqlite3_libversion_number()); assert(strcmp(SQLITE_SOURCE_ID,sqlite3_sourceid())==0);
 assert(sqlite3_open(":memory:",&db)==SQLITE_OK);
 run(db,"CREATE TABLE calls(id INTEGER PRIMARY KEY, label TEXT UNIQUE); BEGIN;");
 assert(sqlite3_prepare_v2(db,"INSERT INTO calls(label) VALUES(?1)",-1,&s,0)==SQLITE_OK);assert(sqlite3_bind_text(s,1,"example",-1,SQLITE_STATIC)==SQLITE_OK);assert(sqlite3_step(s)==SQLITE_DONE);assert(sqlite3_finalize(s)==SQLITE_OK);
 run(db,"COMMIT; BEGIN; INSERT INTO calls(label) VALUES('temporary'); ROLLBACK;");
 assert(count(db,"SELECT count(*) FROM calls WHERE label='example'")==1);
 assert(count(db,"SELECT count(*) FROM calls")==1);
 assert(sqlite3_exec(db,"INSERT INTO calls(label) VALUES('example')",0,0,0)==SQLITE_CONSTRAINT);
 assert(sqlite3_close(db)==SQLITE_OK); puts(sqlite3_sourceid()); puts("SQLite source-built host memory SQL smoke PASS");return 0;
}
