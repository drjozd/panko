"""A bit-banged I2C bus on P0 (SDA = P0_9, SCL = P0_8, as on the ring) with models of the ring's two sensors.

The master drives the pins through P0_SET_DATA_REG / P0_RESET_DATA_REG and switches SDA between output and input
(pull-up) with P0_09_MODE_REG; it reads SDA from P0_DATA_REG. The bus decodes START, STOP, bytes and ACKs from the
pin levels and keeps a transaction log: ("w", addr, [bytes]) and ("r", addr, [bytes]).
"""
P0_DATA, P0_SET, P0_RESET, P0_MODE0 = 0x50003000, 0x50003002, 0x50003004, 0x50003006
SDA_BIT, SCL_BIT = 9, 8


class Device:
    """Registers 0-255 with an auto-incrementing pointer; subclasses override read()/write()."""

    def __init__(self, addr, regs=None):
        self.addr = addr
        self.regs = bytearray(256)
        for k, v in (regs or {}).items():
            self.regs[k] = v
        self.ptr = 0
        self.writes = []

    def write(self, reg, value):
        self.regs[reg] = value
        self.writes.append((reg, value))

    def read(self, reg):
        return self.regs[reg]


class Accel(Device):
    """SC7A20-like: WHO_AM_I 0x0f = 0x11; FIFO_SRC (0x2f) reports ten samples; data registers read a resting hand."""

    def __init__(self):
        super().__init__(0x18, {0x0F: 0x11, 0x2F: 0x0A})   # FIFO_SRC: ten samples waiting at every read
        import os
        # ACCEL_ID70=<value> of register 0x70: 0x28 makes ring_accel_init take the chip for variant 3, else 2
        self.regs[0x70] = int(os.environ.get("ACCEL_ID70", "0"), 0) & 0xFF
        self.n = 0

    def read(self, reg):
        reg &= 0x7F                     # bit 7 of the register address: auto-increment
        if 0x28 <= reg <= 0x2D:
            import os
            v = {0x28: 0x00, 0x29: 0x02, 0x2A: 0x00, 0x2B: 0x10, 0x2C: 0x00, 0x2D: 0x38}[reg]
            # ACCEL_JOLT=<raw units, 4096 a g>: every 40th sample reads that much more on z (a knock)
            jolt = int(os.environ.get("ACCEL_JOLT", "0"), 0)
            if jolt and self.n % 40 == 20 and reg >= 0x2C:
                z = 0x3800 + jolt
                v = z & 0xFF if reg == 0x2C else (z >> 8) & 0xFF
            if reg == 0x2D:
                self.n += 1
            return v
        return self.regs[reg]


class Optical(Device):
    """The optical sensor (ID 0x27 in register 0x00). While running (6a 02 written) its FIFO (count in 0x40, words in
    0x41) holds two-channel frames: channel 0 a constant, channel 1 the recorded pulse in PULSE_FILE (one value per
    line, the last column), else a 1 Hz synthetic wave. Each read of 0x40 makes FRAMES_PER_POLL more frames ready."""

    FRAMES_PER_POLL = 2
    fixed = (0x41,)

    def __init__(self):
        import os
        regs = {0x00: 0x27}
        for kv in os.environ.get("OPTICAL_REGS", "").split(","):
            if "=" in kv:
                k, v = kv.split("=")
                regs[int(k, 16)] = int(v, 16)
        super().__init__(0x44, regs)
        self.fifo = []
        self.k = 0
        self.pulse = []
        path = os.environ.get("PULSE_FILE")
        if path:
            for line in open(path):
                if line.strip() and not line.startswith("#"):
                    self.pulse.append(int(line.split()[-1]))
        self.frames_out = 0

    def running(self):
        return self.regs[0x6A] == 0x02

    def _word(self, v, tag):
        v &= 0x1FFFFF
        return [v & 0xFF, (v >> 8) & 0xFF, ((v >> 16) & 0x1F) | (tag << 5)]

    def phases(self):
        """The four phase results the chip keeps in registers 0x02-0x0d (24 bits each, unsigned): a simple finger.
        Phase n = ambient + K x LED current x on-time (0x1c + n) - S x offset DAC (0x2c + n). The LEDs: phase 1 is
        the red one (current in 0x27), phase 2 the green one (0x28), phase 3 the infrared one (0x29); phase 0 has
        none. OPT_K is the finger's response to green, OPT_KR to red, OPT_KI to infrared. OPT_KI 560: the infrared
        wear probe (LED 16, on-time 5) then reads 44800 above ambient, as a real finger did on 15 Dec (43-48k); at
        the old 150 (12000) firmware 1.215+ takes the model finger for no finger."""
        import os
        e = lambda k, d: int(os.environ.get(k, d))
        s = e("OPT_S", "20000"); amb = e("OPT_AMB", "100000")
        k = (0, e("OPT_KR", "600"), e("OPT_K", "500"), e("OPT_KI", "560"))
        led = (0, self.regs[0x27], self.regs[0x28], self.regs[0x29])
        clamp = lambda v: max(0, min(0xFFFFFF, v))
        return [clamp(amb + k[n] * led[n] * self.regs[0x1C + n] - s * self.regs[0x2C + n]) for n in range(4)]

    def spo2_mode(self):
        return self.regs[0x17] == 0xFF      # all four phases go to the FIFO (heart rate: 0xf5, two of them)

    def read(self, reg):
        if 0x02 <= reg <= 0x0D:
            v = self.phases()[(reg - 2) // 3]
            return (v >> (8 * ((reg - 2) % 3))) & 0xFF
        if reg == 0x40:
            if self.running():
                import math, os
                for _ in range(self.FRAMES_PER_POLL):
                    if self.spo2_mode():
                        # four words a frame: the phase results, with a pulse on red (1) and infrared (3):
                        # SPO2_ACR / SPO2_ACI counts of amplitude, SPO2_BPM beats a minute
                        ph = self.phases()
                        w = math.sin(self.k / 25.0 * 2 * math.pi * float(os.environ.get("SPO2_BPM", "72")) / 60.0)
                        ph[1] = int(ph[1] + float(os.environ.get("SPO2_ACR", "600")) * w)
                        ph[3] = int(ph[3] + float(os.environ.get("SPO2_ACI", "1200")) * w)
                        self.k += 1
                        for tag in range(4):
                            self.fifo += self._word(ph[tag], tag)
                        continue
                    v = self.pulse[self.k % len(self.pulse)] if self.pulse else int(70000 + 1500 * math.sin(self.k / 24.2 * 2 * math.pi))
                    self.k += 1
                    self.fifo += self._word(1000, 0) + self._word(v, 1)
            return min(len(self.fifo) // 3, 255)
        if reg == 0x41:
            if self.fifo:
                return self.fifo.pop(0)
            return 0
        return self.regs[reg]

    def write(self, reg, value):
        super().write(reg, value)
        if (reg == 0x6A and value != 0x02) or (reg == 0x4D and value == 0x01) or reg == 0x01:
            self.fifo = []


class Bus:
    def __init__(self, devices):
        self.dev = {d.addr: d for d in devices}
        self.sda_out = 1          # what the master drives when SDA is an output
        self.sda_output = True
        self.scl = 1
        self.slave_sda = 1        # what the addressed slave drives (1 = released)
        self.state = "idle"
        self.bits = []
        self.cur = None           # device being talked to
        self.rw = None
        self.first = True         # next written byte is the register pointer
        self.txn = None
        self.log = []
        self.out_byte = None
        self.out_bit = 0
        self.ack_phase = False
        self.master_acked = True

    def sda(self):
        m = self.sda_out if self.sda_output else 1
        return m & self.slave_sda

    def _start(self):
        self._end_txn()
        self.state = "addr"
        self.bits = []
        self.ack_phase = False
        self.slave_sda = 1

    def _end_txn(self):
        if self.txn and (self.txn[2] or self.txn[0] == "r"):
            self.log.append(tuple(self.txn))
        self.txn = None

    def _stop(self):
        self._end_txn()
        self.state = "idle"
        self.slave_sda = 1

    def set_pins(self, sda=None, scl=None):
        old_sda, old_scl = self.sda(), self.scl
        if sda is not None:
            self.sda_out = sda
        new_sda = self.sda()
        if scl is None:
            if old_scl and old_sda and not new_sda:
                self._start()
            elif old_scl and not old_sda and new_sda:
                self._stop()
            return
        if scl and not old_scl:
            self._rise()
        elif not scl and old_scl:
            self.scl = 0
            self._fall()
        self.scl = scl

    def set_output(self, out):
        old = self.sda()
        self.sda_output = out
        new = self.sda()
        if self.scl and old and not new:
            self._start()
        elif self.scl and not old and new:
            self._stop()

    def _rise(self):
        self.scl = 1
        if self.state == "idle":
            return
        if self.ack_phase:
            if self.state == "read_data":
                self.master_acked = self.sda() == 0
            return
        if self.state in ("addr", "write_data"):
            self.bits.append(self.sda())

    def _fall(self):
        if self.state == "idle":
            return
        if self.ack_phase:
            # end of the ACK clock
            self.ack_phase = False
            self.slave_sda = 1
            if self.state == "read_data":
                if not self.master_acked:
                    self.state = "wait"          # NACK: the master stops next
                    return
                self._load_read_byte()
            return
        if self.state in ("addr", "write_data") and len(self.bits) == 8:
            b = 0
            for x in self.bits:
                b = b << 1 | x
            self.bits = []
            if self.state == "addr":
                addr, rw = b >> 1, b & 1
                self.cur = self.dev.get(addr)
                self.rw = rw
                self.txn = ["r" if rw else "w", addr, []]
                if self.cur is None:
                    self.state = "wait"
                    return
                self.slave_sda = 0               # ACK
                self.ack_phase = True
                if rw:
                    self.state = "read_data"
                    self._pending_load = True
                else:
                    self.state = "write_data"
                    self.first = True
                return
            # a data byte written
            self.txn[2].append(b)
            if self.first:
                self.cur.ptr = b
                self.first = False
            else:
                self.cur.write(self.cur.ptr, b)
                self.cur.ptr = (self.cur.ptr + 1) & 0xFF
            self.slave_sda = 0
            self.ack_phase = True
            return
        if self.state == "read_data":
            if self.out_byte is None:
                self._load_read_byte()
                return
            self.out_bit += 1
            if self.out_bit == 8:
                self.out_byte = None
                self.slave_sda = 1
                self.ack_phase = True
                return
            self.slave_sda = (self.out_val >> (7 - self.out_bit)) & 1

    def _load_read_byte(self):
        v = self.cur.read(self.cur.ptr)
        if self.cur.ptr not in getattr(self.cur, "fixed", ()):      # a FIFO register doesn't advance the pointer
            self.cur.ptr = (self.cur.ptr + 1) & 0xFF
        self.txn[2].append(v)
        self.out_val = v
        self.out_byte = True
        self.out_bit = 0
        self.slave_sda = (v >> 7) & 1


class P0:
    """Glue between the emulator's register hooks and the bus."""

    def __init__(self, bus):
        self.bus = bus
        self.data = 0x0FFF

    def on_write(self, addr, value, size):
        mask = value & 0xFFFF
        if addr == P0_SET:
            self.data |= mask
            self._apply(mask, 1)
        elif addr == P0_RESET:
            self.data &= ~mask
            self._apply(mask, 0)
        elif addr == P0_DATA:
            changed = (self.data ^ mask)
            self.data = mask
            self._apply(changed, None)
        elif addr == P0_MODE0 + 2 * SDA_BIT:
            self.bus.set_output(((value >> 8) & 3) == 3)

    def _apply(self, mask, level):
        sda = scl = None
        if mask & (1 << SDA_BIT):
            sda = level if level is not None else (self.data >> SDA_BIT) & 1
        if mask & (1 << SCL_BIT):
            scl = level if level is not None else (self.data >> SCL_BIT) & 1
        if sda is not None:
            self.bus.set_pins(sda=sda)
        if scl is not None:
            self.bus.set_pins(scl=scl)

    def read_data(self):
        import os
        v = self.data & ~(1 << SDA_BIT) & ~0x80
        # P0_7 is the charger's status line: high (pulled up) off the charger, low while charging (P0_7=0)
        v |= 0x80 if os.environ.get("P0_7", "1") != "0" else 0
        return v | (self.bus.sda() << SDA_BIT)
