// SPDX-License-Identifier: GPL-2.0-or-later

// ds4uhid <seconds> <button> <hold from s> <hold to s>: a DualShock 4 on USB through /dev/uhid, which
// hid-playstation drives as a real one (gamepad, touchpad and motion sensors nodes sharing its address);
// holds cross, circle, square, triangle or r2 between the two times, prints the input nodes it got
#include <fcntl.h>
#include <linux/uhid.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
static const unsigned char rd[] = {
    0x05, 0x01, 0x09, 0x05, 0xA1, 0x01,
    0x85, 0x01, 0x06, 0x00, 0xFF, 0x09, 0x20, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x3F, 0x81, 0x02,
    0x85, 0x05, 0x09, 0x21, 0x95, 0x1F, 0x91, 0x02,
    0x85, 0x02, 0x09, 0x24, 0x95, 0x24, 0xB1, 0x02,
    0x85, 0x12, 0x09, 0x25, 0x95, 0x0F, 0xB1, 0x02,
    0x85, 0xA3, 0x09, 0x26, 0x95, 0x30, 0xB1, 0x02,
    0xC0};
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
static void le16(unsigned char* p, int v) { p[0] = v & 0xff; p[1] = (v >> 8) & 0xff; }
static void reply(int fd, struct uhid_event* in) {
  struct uhid_event out = {0};
  out.type = UHID_GET_REPORT_REPLY;
  out.u.get_report_reply.id = in->u.get_report.id;
  unsigned char* d = out.u.get_report_reply.data;
  int n = 0;
  switch (in->u.get_report.rnum) {
  case 0x12: n = 16; d[1] = 0x24; d[2] = 0x4d; d[3] = 0x3c; d[4] = 0x2b; d[5] = 0x1a; d[6] = 0xfe; break;
  case 0xa3: n = 49; break;
  case 0x02:
    n = 37;
    for (int i = 0; i < 3; ++i) { le16(d + 7 + 4 * i, 8000); le16(d + 9 + 4 * i, -8000); }
    le16(d + 19, 540); le16(d + 21, 540);
    for (int i = 0; i < 3; ++i) { le16(d + 23 + 4 * i, 8192); le16(d + 25 + 4 * i, -8192); }
    break;
  default: out.u.get_report_reply.err = 5;
  }
  d[0] = in->u.get_report.rnum;
  out.u.get_report_reply.size = n;
  write(fd, &out, sizeof(out));
}
int main(int argc, char** argv) {
  double total = argc > 1 ? atof(argv[1]) : 20, from = argc > 3 ? atof(argv[3]) : 1e9, to = argc > 4 ? atof(argv[4]) : 0;
  const char* button = argc > 2 ? argv[2] : "none";
  int fd = open("/dev/uhid", O_RDWR | O_CLOEXEC);
  if (fd < 0) { perror("uhid"); return 1; }
  struct uhid_event c = {0};
  c.type = UHID_CREATE2;
  strcpy((char*)c.u.create2.name, "Wireless Controller");
  strcpy((char*)c.u.create2.phys, "ds4test/0");
  c.u.create2.rd_size = sizeof(rd);
  c.u.create2.bus = BUS_USB;
  c.u.create2.vendor = 0x054c;
  c.u.create2.product = 0x09cc;
  c.u.create2.version = 0x0100;
  memcpy(c.u.create2.rd_data, rd, sizeof(rd));
  if (write(fd, &c, sizeof(c)) < 0) { perror("create"); return 1; }
  double t0 = now(), next = t0;
  unsigned char counter = 0;
  printf("created\n"); fflush(stdout);
  while (now() - t0 < total) {
    struct pollfd p = {fd, POLLIN, 0};
    if (poll(&p, 1, 1) > 0) {
      struct uhid_event e;
      if (read(fd, &e, sizeof(e)) > 0) {
        if (e.type == UHID_GET_REPORT) reply(fd, &e);
        else if (e.type == UHID_SET_REPORT) {
          struct uhid_event r = {0}; r.type = UHID_SET_REPORT_REPLY; r.u.set_report_reply.id = e.u.set_report.id;
          write(fd, &r, sizeof(r));
        }
      }
    }
    double t = now() - t0;
    if (now() < next) continue;
    next += 0.004;
    int held = t >= from && t < to;
    struct uhid_event in = {0};
    in.type = UHID_INPUT2;
    in.u.input2.size = 64;
    unsigned char* r = in.u.input2.data;
    r[0] = 0x01; r[1] = r[2] = r[3] = r[4] = 0x80;
    r[5] = 0x08; // hat released
    if (held && !strcmp(button, "square")) r[5] |= 0x10;
    if (held && !strcmp(button, "cross")) r[5] |= 0x20;
    if (held && !strcmp(button, "circle")) r[5] |= 0x40;
    if (held && !strcmp(button, "triangle")) r[5] |= 0x80;
    if (held && !strcmp(button, "share")) r[6] |= 0x10;
    if (held && !strcmp(button, "r2")) { r[6] |= 0x08; r[9] = 0xff; }
    r[7] = (counter++ & 0x3f) << 2;
    le16(r + 20, 8192); // accel: lying flat
    r[30] = 0x1b;      // cable plugged, battery
    r[33] = 1; r[35] = 0x80; r[39] = 0x80; // no finger on the touchpad
    write(fd, &in, sizeof(in));
    if ((int)t != (int)(t - 0.004)) { printf("%.0f s %s\n", t, held ? "held" : "free"); fflush(stdout); }
  }
  struct uhid_event d = {0}; d.type = UHID_DESTROY; write(fd, &d, sizeof(d));
  printf("destroyed\n");
  return 0;
}
