package com.netchamo.sdformat.core;

/** Ready-made format profiles. */
public enum Preset {
    SD_STANDARD("מצלמות ומכשירים – תקן SD",
            "כמו SD Card Formatter הרשמי: FAT16 עד 2GB, FAT32 עד 32GB, exFAT מעל. יישור לבלוקי המחיקה של הכרטיס לביצועים מרביים. מומלץ למצלמות, רחפנים ומקליטים."),
    MIXER_SD("מיקסרים – Behringer / Midas (כרטיס SD)",
            "X-LIVE (X32), DN32-LIVE (M32), WING ו-WING Compact/Rack: FAT32 עם cluster של 32KB ויישור 4MB. רשמית עד 32GB; בכרטיס גדול יותר הכול יפורמט ל-FAT32 (לא רשמי), או הפעל את ההגבלה ל-32GB."),
    MIXER_USB("מיקסרים – הקלטה ל-USB (X32 / M32 / WING / XR)",
            "דיסק-און-קי או קורא כרטיסים לחיבור USB במיקסר: FAT32 בכל גודל, cluster של 32KB, מחיצה אחת."),
    FAT32_ANY("FAT32 בכל גודל",
            "FAT32 גם לכרטיסים מעל 32GB (מה ש-Windows לא מאפשר). מתאים לציוד ישן, רכב, רמקולים ונגנים. מגבלה: קובץ בודד עד 4GB."),
    EXFAT("exFAT",
            "לכרטיסים גדולים וקבצים מעל 4GB: וידאו 4K, גיבויים. נתמך במחשבים ובמצלמות חדשות."),
    FAT16("FAT16 – כרטיסים קטנים וציוד ישן",
            "לכרטיסים עד 2GB (עד 4GB עם cluster של 64KB). לסמפלרים, מכשירי MIDI ומצלמות ישנות."),
    CUSTOM("מותאם אישית",
            "בחירה ידנית של מערכת קבצים, גודל cluster, יישור, טבלת מחיצות וגודל מחיצה.");

    public final String title;
    public final String description;

    Preset(String title, String description) {
        this.title = title;
        this.description = description;
    }

    public boolean isMixer() {
        return this == MIXER_SD || this == MIXER_USB;
    }

    /** Options this preset uses for a card of {@code sectors} sectors (label/erase kept from base). */
    public FormatOptions options(long sectors, FormatOptions base) {
        FormatOptions o = base.copy();
        switch (this) {
            case SD_STANDARD:
                o.fs = SdSpec.recommendedFs(sectors);
                o.clusterBytes = 0;
                o.align = FormatOptions.Align.SD_SPEC;
                o.partitionTable = true;
                o.maxPartitionBytes = 0;
                break;
            case MIXER_SD:
                o.fs = FsType.FAT32;
                o.clusterBytes = 32768;
                o.align = FormatOptions.Align.MIB_4;
                o.partitionTable = true;
                // maxPartitionBytes comes from the "limit to 32GB" switch in base
                break;
            case MIXER_USB:
            case FAT32_ANY:
                o.fs = FsType.FAT32;
                o.clusterBytes = sectors <= 4_194_304L ? 0 : 32768;
                o.align = FormatOptions.Align.MIB_4;
                o.partitionTable = true;
                o.maxPartitionBytes = 0;
                break;
            case EXFAT:
                o.fs = FsType.EXFAT;
                o.clusterBytes = 0;
                o.align = FormatOptions.Align.SD_SPEC;
                o.partitionTable = true;
                o.maxPartitionBytes = 0;
                break;
            case FAT16:
                o.fs = FsType.FAT16;
                o.clusterBytes = 0;
                o.align = FormatOptions.Align.SD_SPEC;
                o.partitionTable = true;
                o.maxPartitionBytes = 0;
                break;
            case CUSTOM:
            default:
                break;
        }
        return o;
    }
}
