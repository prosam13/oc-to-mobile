package com.spz.octomobile.runtime;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Минимальная проверка ELF: магия, разрядность, машина.
 * Нужна, чтобы ловить битый payload (обрезанная распаковка, ассет не той ABI)
 * до попытки запуска — иначе получаем невнятный "exec format error".
 */
public final class Elf {

    private static final String TAG = "OCMobile";
    private static final int EI_CLASS_64 = 2;
    private static final int EM_AARCH64 = 0xB7;
    private static final int EM_X86_64 = 0x3E;
    private static final int EM_ARM = 0x28;

    private Elf() {
    }

    public static final class Info {
        public final boolean elf;
        public final int bits;
        public final int machine;

        Info(boolean elf, int bits, int machine) {
            this.elf = elf;
            this.bits = bits;
            this.machine = machine;
        }

        public boolean isAarch64() {
            return elf && bits == 64 && machine == EM_AARCH64;
        }

        public String machineName() {
            switch (machine) {
                case EM_AARCH64:
                    return "aarch64";
                case EM_X86_64:
                    return "x86_64";
                case EM_ARM:
                    return "arm";
                default:
                    return "0x" + Integer.toHexString(machine);
            }
        }

        @Override
        public String toString() {
            return elf ? ("ELF" + bits + "/" + machineName()) : "не ELF";
        }
    }

    public static Info inspect(File f) {
        if (f == null || !f.isFile() || f.length() < 20) {
            return new Info(false, 0, 0);
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            byte[] head = new byte[20];
            raf.readFully(head);
            boolean magic = (head[0] & 0xFF) == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F';
            if (!magic) {
                return new Info(false, 0, 0);
            }
            int bits = head[4] == 2 ? 64 : 32;
            // e_machine: uint16 в порядке, заданном e_ident[EI_DATA]
            int machine = (head[18] & 0xFF) | ((head[19] & 0xFF) << 8);
            return new Info(true, bits, machine);
        } catch (IOException e) {
            return new Info(false, 0, 0);
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                    // закрытие файла не критично
                }
            }
        }
    }

    /**
     * Проверяет, что файл — исполняемый ELF под нужную машину, и логирует вердикт.
     */
    public static boolean check(File f, String expectedMachine) {
        Info info = inspect(f);
        boolean ok;
        if ("aarch64".equals(expectedMachine)) {
            ok = info.isAarch64();
        } else if ("x86_64".equals(expectedMachine)) {
            ok = info.elf && info.bits == 64 && info.machine == EM_X86_64;
        } else {
            ok = info.elf;
        }
        if (!ok) {
            Log.e(TAG, "ELF-проверка не прошла: " + f + " -> " + info
                    + " (ожидали " + expectedMachine + ", размер " + (f == null ? -1 : f.length()) + " Б)");
        } else {
            Log.i(TAG, "ELF ok: " + f.getName() + " -> " + info + ", " + f.length() + " Б");
        }
        return ok;
    }
}
