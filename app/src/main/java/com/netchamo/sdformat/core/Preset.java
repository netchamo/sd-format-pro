package com.netchamo.sdformat.core;

/** Ready-made format profiles. */
public enum Preset {
    SD_STANDARD("מצלמות ומכשירים",
            "מצלמות · רחפנים · מקליטים · תקן SD",
            "כמו הכלי הרשמי של יצרני הכרטיסים: FAT16 עד 2GB, FAT32 עד 32GB ו-exFAT מעל. הנתונים מיושרים לבלוקי המחיקה של הכרטיס לביצועים מרביים."),
    MIXER_USB("מיקסרים – הקלטה ל-USB",
            "X32 · M32 · WING · XR18 · DM",
            "לדיסק און קי או לקורא כרטיסים שמחובר ליציאת ה-USB של המיקסר: FAT32 בכל גודל, יחידת הקצאה של 32KB ומחיצה אחת."),
    MIXER_SD("מיקסרים – כרטיס SD",
            "X-LIVE · DN32-LIVE · WING",
            "לחריצי ה-SD של כרטיס ההקלטה: FAT32 עם יחידת הקצאה של 32KB ויישור של 4MB. רשמית עד 32GB; בכרטיס גדול יותר אפשר להגביל את המחיצה ל-32GB."),
    FAT32_ANY("FAT32 בכל גודל",
            "רכב · רמקולים · נגנים · ציוד ישן",
            "FAT32 גם בכרטיסים מעל 32GB, מה ש-Windows לא מאפשר. מגבלה: קובץ בודד עד 4GB."),
    EXFAT("exFAT",
            "וידאו 4K · קבצים גדולים · גיבויים",
            "לכרטיסים גדולים ולקבצים מעל 4GB. נתמך במחשבים ובמצלמות חדשות."),
    FAT16("FAT16",
            "כרטיסים קטנים · סמפלרים · ציוד ותיק",
            "לכרטיסים עד 2GB (עד 4GB עם יחידת הקצאה של 64KB)."),
    CUSTOM("מותאם אישית",
            "שליטה מלאה בכל פרמטר",
            "בחירה ידנית של מערכת קבצים, יחידת הקצאה, יישור, טבלת מחיצות וגודל מחיצה.");

    public final String title;
    public final String subtitle;
    public final String description;

    Preset(String title, String subtitle, String description) {
        this.title = title;
        this.subtitle = subtitle;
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
