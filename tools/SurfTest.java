import com.netchamo.sdformat.core.*;
import java.io.*;
public class SurfTest {
    public static void main(String[] a) throws Exception {
        final FileBlockDevice real = new FileBlockDevice(new File(a[0]));
        final long claimed = Long.parseLong(a[1]);
        BlockDevice fake = new BlockDevice() {
            public int getBlockSize() { return 512; }
            public long getBlockCount() { return claimed; }
            public void read(long l, byte[] b, int c) throws IOException { byte[] t=new byte[512]; for(int i=0;i<c;i++){ real.read((l+i)%real.getBlockCount(), t,1); System.arraycopy(t,0,b,i*512,512);} }
            public void write(long l, byte[] b, int c) throws IOException { byte[] t=new byte[512]; for(int i=0;i<c;i++){ System.arraycopy(b,i*512,t,0,512); real.write((l+i)%real.getBlockCount(), t,1);} }
            public int getMaxTransferBlocks() { return 256; }
            public void flush() {}
            public String describe() { return "fake"; }
        };
        SurfaceTest.Result r = new SurfaceTest(fake, null).run(SurfaceTest.Mode.valueOf(a[2]));
        System.out.println("RESULT passed=" + r.passed() + " fake=" + r.fake());
    }
}
