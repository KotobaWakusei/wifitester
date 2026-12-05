/*
 * bionic-shim.h — glibc conveniences that Android's Bionic libc omits.
 *
 * reaver-wps-fork-t6x calls ualarm(3) in src/wpsmon.c. Bionic has no
 * ualarm(), and clang's default ISO C99 mode turns the implicit
 * declaration into a hard error ("call to undeclared function 'ualarm'").
 *
 * This header is force-included (-include) into every reaver translation
 * unit and provides a static-inline replacement with matching semantics.
 *
 * NOTE: daemon(3) is deliberately NOT shimmed here. Bionic DOES provide it
 * (unistd.h declares "int daemon(int, int)"), so a same-named shim collides
 * with the libc prototype and makes configure's conftest fail with
 * "C compiler cannot create executables".  reaver's src/utils/os_unix.c
 * calls the real daemon(3) on the non-__APPLE__ path, which works on Bionic.
 *
 * bzero(3) is likewise NOT shimmed: Bionic defines it as an inline macro in
 * <strings.h> (included below).  reaver's lwe/iwlib.c called bzero() without
 * that header, which is what made the previous build fail with
 * "call to undeclared library function 'bzero'".  Including <strings.h>
 * makes the macro visible to every reaver translation unit.
 */
#ifndef WIFITESTER_BIONIC_SHIM_H
#define WIFITESTER_BIONIC_SHIM_H

#include <sys/types.h>
#include <sys/time.h>
#include <strings.h>   /* Bionic defines bzero() as an inline macro here */

/*
 * ualarm(usec, interval): reaver's monitor() installs a SIGALRM handler and
 * calls ualarm(CHANNEL_INTERVAL, CHANNEL_INTERVAL) as a recurring ~1s
 * (999999us) channel-hop timer, plus ualarm(0, 0) to disarm it.
 * setitimer(ITIMER_REAL) fires SIGALRM with the identical first-fire and
 * interval semantics, so this is a drop-in.
 */
static inline useconds_t ualarm(useconds_t usecs, useconds_t interval)
{
    struct itimerval it;

    it.it_value.tv_sec     = (time_t)(usecs / 1000000u);
    it.it_value.tv_usec    = (suseconds_t)(usecs % 1000000u);
    it.it_interval.tv_sec  = (time_t)(interval / 1000000u);
    it.it_interval.tv_usec = (suseconds_t)(interval % 1000000u);

    if (setitimer(ITIMER_REAL, &it, NULL) < 0)
        return (useconds_t)-1;
    return 0;
}

#endif /* WIFITESTER_BIONIC_SHIM_H */
