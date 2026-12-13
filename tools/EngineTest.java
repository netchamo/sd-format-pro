import com.netchamo.sdformat.core.*;
import java.io.File;

public class EngineTest {
    public static void main(String[] a) throws Exception {
        File f = new File(a[0]);
        Preset preset = Preset.valueOf(a[1]);
        FileBlockDevice d = new FileBlockDevice(f);
        FormatOptions base = new FormatOptions();
        base.label = a.length > 2 ? a[2] : "";
        if (a.length > 3) base.maxPartitionBytes = Long.parseLong(a[3]);
        FormatOptions o = preset.options(d.getBlockCount(), base);
        if (a.length > 4) { o.fs = FsType.valueOf(a[4]); o.clusterBytes = Integer.parseInt(a[5]); o.partitionTable = !a[6].equals("nombr"); }
        Layout l = Layout.plan(d.getBlockCount(), o);
        new Formatter(d, null).format(l, o);
        System.out.println("PLAN " + l.summary() + " part=" + l.partStart + "+" + l.partSectors);
        System.out.println(Inspector.inspect(d).text().replace('\n', '|'));
        d.close();
    }
}
