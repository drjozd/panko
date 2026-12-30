/*
 * The kit's Reset_Handler ends by calling _start. That used to be the C library's (crt0), which clears .bss a second
 * time and sets up exit handlers and file tables this firmware never uses: about 560 bytes of code and 480 of RAM.
 * The stack pointer comes from the vector table and Reset_Handler has already copied .data and cleared .bss and the
 * retained data, so all that is left to do is start main, which never returns. Linked with -nostartfiles (1.223).
 */
extern int main(void);

__attribute__((used, noreturn)) void _start(void)
{
    main();
    for (;;) { }
}
