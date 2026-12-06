/* dafitd — one root daemon that injects input for the DaFitRemap module.
 *
 * Why this exists: the obvious design has the hooked app shell out to "su" and
 * run "input keyevent". That requires giving a closed-source vendor app
 * permanent root, which is indefensible — and on Android 11/ColorOS it does not
 * even work: the app runs in SELinux domain u:r:untrusted_app:s0, and Magisk's
 * su refuses there (measured: rc=1, no output) while succeeding for the same uid
 * from a root shell. So instead: this daemon holds the privilege, the app holds
 * none. It only opens a TCP socket to localhost.
 *
 * Protocol, line based, on 127.0.0.1:5557
 *     cfg          -> the module's prefs XML verbatim, then a line "--END--"
 *     key <code>   -> inject one key press. <code> is an ANDROID key code
 *                     (KeyEvent.KEYCODE_*), translated here for uinput.
 *     wheel <n>    -> n wheel notches, positive = down
 *
 * Key codes are the trap: uinput wants LINUX codes, `input keyevent` wants
 * ANDROID codes, and they disagree (page down is 109 vs 93). The table below
 * bridges only what is declared; anything else falls back to `input keyevent`,
 * which costs ~700 ms because it starts an app_process.
 *
 * Build: gcc -O2 -o dafitd dafitd.c
 * Run:   sudo ./dafitd
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <linux/uinput.h>
#include <linux/input-event-codes.h>

#define PORT 5557
#define CFG_PATH "/data/data/ai.deepseek.dafitremap/shared_prefs/dafitremap.xml"

#ifndef KEY_NEXTSONG
#define KEY_NEXTSONG 163
#endif
#ifndef KEY_PREVIOUSSONG
#define KEY_PREVIOUSSONG 165
#endif
#ifndef KEY_PLAYPAUSE
#define KEY_PLAYPAUSE 164
#endif
#ifndef KEY_STOPCD
#define KEY_STOPCD 166
#endif
#ifndef KEY_PLAY
#define KEY_PLAY 207
#endif
#ifndef KEY_PAUSE
#define KEY_PAUSE 119
#endif
#ifndef KEY_CAMERA
#define KEY_CAMERA 212
#endif

/* { Android key code, Linux key code } */
static const struct { int android, linux_; } MAP[] = {
    { 92,  KEY_PAGEUP },        /* KEYCODE_PAGE_UP        */
    { 93,  KEY_PAGEDOWN },      /* KEYCODE_PAGE_DOWN      */
    { 19,  KEY_UP },            /* KEYCODE_DPAD_UP        */
    { 20,  KEY_DOWN },          /* KEYCODE_DPAD_DOWN      */
    { 21,  KEY_LEFT },          /* KEYCODE_DPAD_LEFT      */
    { 22,  KEY_RIGHT },         /* KEYCODE_DPAD_RIGHT     */
    { 66,  KEY_ENTER },         /* KEYCODE_ENTER          */
    { 111, KEY_ESC },           /* KEYCODE_ESCAPE         */
    { 61,  KEY_TAB },           /* KEYCODE_TAB            */
    { 122, KEY_HOME },          /* KEYCODE_MOVE_HOME      */
    { 123, KEY_END },           /* KEYCODE_MOVE_END       */
    { 87,  KEY_NEXTSONG },      /* KEYCODE_MEDIA_NEXT     */
    { 88,  KEY_PREVIOUSSONG },  /* KEYCODE_MEDIA_PREVIOUS */
    { 85,  KEY_PLAYPAUSE },     /* KEYCODE_MEDIA_PLAY_PAUSE */
    { 86,  KEY_STOPCD },        /* KEYCODE_MEDIA_STOP     */
    { 126, KEY_PLAY },          /* KEYCODE_MEDIA_PLAY     */
    { 127, KEY_PAUSE },         /* KEYCODE_MEDIA_PAUSE    */
    { 27,  KEY_CAMERA },        /* KEYCODE_CAMERA         */
    { 24,  KEY_VOLUMEUP },      /* KEYCODE_VOLUME_UP      */
    { 25,  KEY_VOLUMEDOWN },    /* KEYCODE_VOLUME_DOWN    */
    { 131, KEY_F1 }, { 132, KEY_F2 }, { 133, KEY_F3 },
    { 134, KEY_F4 }, { 135, KEY_F5 },
};
#define NMAP ((int)(sizeof MAP / sizeof MAP[0]))

static int ui = -1;

static int to_linux(int android) {
    for (int i = 0; i < NMAP; i++) {
        if (MAP[i].android == android) return MAP[i].linux_;
    }
    return -1;
}

static int ui_open(void) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) { perror("open /dev/uinput"); return -1; }

    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    for (int i = 0; i < NMAP; i++) ioctl(fd, UI_SET_KEYBIT, MAP[i].linux_);
    ioctl(fd, UI_SET_EVBIT, EV_REL);
    ioctl(fd, UI_SET_RELBIT, REL_WHEEL);

    struct uinput_setup us;
    memset(&us, 0, sizeof us);
    us.id.bustype = BUS_USB;
    us.id.vendor = 0x1209;
    us.id.product = 0x0003;
    snprintf(us.name, sizeof us.name, "dafitd-keys");

    if (ioctl(fd, UI_DEV_SETUP, &us) < 0) { perror("UI_DEV_SETUP"); return -1; }
    if (ioctl(fd, UI_DEV_CREATE) < 0) { perror("UI_DEV_CREATE"); return -1; }
    return fd;
}

static void syn(int fd) {
    struct input_event ev;
    memset(&ev, 0, sizeof ev);
    ev.type = EV_SYN; ev.code = SYN_REPORT; ev.value = 0;
    write(fd, &ev, sizeof ev);
}

static void tap(int linux_code) {
    struct input_event ev;
    memset(&ev, 0, sizeof ev);
    ev.type = EV_KEY; ev.code = linux_code; ev.value = 1;
    write(ui, &ev, sizeof ev);
    syn(ui);
    memset(&ev, 0, sizeof ev);
    ev.type = EV_KEY; ev.code = linux_code; ev.value = 0;
    write(ui, &ev, sizeof ev);
    syn(ui);
}

static void wheel(int n) {
    int step = n > 0 ? 1 : -1, count = n > 0 ? n : -n;
    for (int i = 0; i < count; i++) {
        struct input_event ev;
        memset(&ev, 0, sizeof ev);
        ev.type = EV_REL; ev.code = REL_WHEEL; ev.value = step;
        write(ui, &ev, sizeof ev);
        syn(ui);
    }
}

static void send_all(int fd, const char *s) {
    size_t n = strlen(s), off = 0;
    while (off < n) {
        ssize_t w = write(fd, s + off, n - off);
        if (w <= 0) return;
        off += (size_t) w;
    }
}

static void do_cfg(int fd) {
    FILE *f = fopen(CFG_PATH, "r");
    if (!f) {
        send_all(fd, "error=cannot-read-prefs\n--END--\n");
        return;
    }
    char buf[4096];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, f)) > 0) {
        if (write(fd, buf, n) <= 0) break;
    }
    fclose(f);
    send_all(fd, "\n--END--\n");
}

static void handle(int fd, char *line) {
    if (strncmp(line, "key ", 4) == 0) {
        int android = atoi(line + 4);
        int linux_code = to_linux(android);
        if (linux_code >= 0) {
            tap(linux_code);
            printf("key android=%d linux=%d via uinput\n", android, linux_code);
        } else {
            char cmd[64];
            snprintf(cmd, sizeof cmd, "input keyevent %d &", android);
            system(cmd);
            printf("key android=%d via input fallback\n", android);
        }
    } else if (strncmp(line, "wheel ", 6) == 0) {
        wheel(atoi(line + 6));
        printf("wheel %s\n", line + 6);
    } else if (strcmp(line, "cfg") == 0) {
        do_cfg(fd);
        printf("cfg sent\n");
    }
    fflush(stdout);
}

int main(void) {
    /* Auto-reap the per-client children. Without this every client that
     * disconnects leaves a zombie: measured, two <defunct> dafitd entries after
     * a day, because nothing ever called waitpid(). */
    signal(SIGCHLD, SIG_IGN);

    ui = ui_open();
    if (ui < 0) return 1;

    int srv = socket(AF_INET, SOCK_STREAM, 0);
    if (srv < 0) { perror("socket"); return 1; }
    int one = 1;
    setsockopt(srv, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);

    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    a.sin_port = htons(PORT);
    if (bind(srv, (struct sockaddr *) &a, sizeof a) < 0) { perror("bind"); return 1; }
    if (listen(srv, 4) < 0) { perror("listen"); return 1; }

    printf("dafitd ready on 127.0.0.1:%d (%d keys declared)\n", PORT, NMAP);
    fflush(stdout);

    for (;;) {
        int c = accept(srv, NULL, NULL);
        if (c < 0) {
            if (errno == EINTR) continue;
            perror("accept");
            return 1;
        }

        /* Fork per client: the module keeps its socket open for the life of the
         * app, so a single-threaded accept loop would never serve anyone else. */
        pid_t pid = fork();
        if (pid == 0) {
            close(srv);
            printf("client connected\n");
            fflush(stdout);

            char buf[8192];
            size_t used = 0;
            for (;;) {
                ssize_t n = read(c, buf + used, sizeof buf - used - 1);
                if (n <= 0) break;
                used += (size_t) n;
                buf[used] = 0;
                char *line = buf, *nl;
                while ((nl = strchr(line, '\n')) != NULL) {
                    *nl = 0;
                    if (*line) handle(c, line);
                    line = nl + 1;
                }
                used = strlen(line);
                memmove(buf, line, used);
            }
            close(c);
            printf("client disconnected\n");
            fflush(stdout);
            _exit(0);
        }
        if (pid < 0) perror("fork");
        close(c);   /* parent keeps listening */
    }
}
