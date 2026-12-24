// The Rust side (ios/core/src/lib.rs says what each call takes and gives).
#include <stdbool.h>

void sf_listen(void (*on_event)(const char *json));
char *sf_call(const char *name, const char *args);
void sf_free(char *value);
