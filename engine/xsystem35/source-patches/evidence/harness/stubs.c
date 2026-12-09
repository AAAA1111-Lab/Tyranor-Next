/* s39ain.c 依赖的报错入口：签名必须与 system.h 一致 */
#include <stdio.h>
#include <stdarg.h>
#include "stubs.h"

int sys_error(char *format, ...) {
    va_list ap;
    va_start(ap, format);
    fputs("[sys_error] ", stderr);
    vfprintf(stderr, format, ap);
    va_end(ap);
    return 0;
}

void sys_message(int lv, char *format, ...) {
    va_list ap;
    if (lv > 1)          /* 只打印 warning 以上，避免 fuzz 刷屏 */
        return;
    va_start(ap, format);
    fputs("[sys_message] ", stderr);
    vfprintf(stderr, format, ap);
    va_end(ap);
}
