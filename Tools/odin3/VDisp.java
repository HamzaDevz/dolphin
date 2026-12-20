// SPDX-License-Identifier: GPL-2.0-or-later

// VDisp <count> <period s>: from the shell user, creates then releases a small private virtual display,
// count times; each one changes the display viewports, as the HDMI and the Odin's screen did on 12/20
import android.graphics.PixelFormat;
import android.hardware.display.VirtualDisplayConfig;
import android.media.ImageReader;
import android.os.Binder;
import android.os.IBinder;
import java.lang.reflect.Method;

public final class VDisp {
    public static void main(String[] args) throws Exception {
        int count = Integer.parseInt(args[0]);
        long period = (long) (Double.parseDouble(args[1]) * 1000);
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "display");
        Object dm = Class.forName("android.hardware.display.IDisplayManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
        Method create = null, release = null;
        for (Method m : dm.getClass().getMethods()) {
            if (m.getName().equals("createVirtualDisplay")) create = m;
            if (m.getName().equals("releaseVirtualDisplay")) release = m;
        }
        ImageReader reader = ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 2);
        for (int i = 0; i < count; ++i) {
            Object callback = Class.forName("android.hardware.display.IVirtualDisplayCallback$Stub").getMethod("asInterface", IBinder.class).invoke(null, new Binder());
            VirtualDisplayConfig config = new VirtualDisplayConfig.Builder("odin3-probe", 64, 64, 160).setSurface(reader.getSurface()).setFlags(Integer.parseInt(args[2])).build();
            int id = (int) create.invoke(dm, config, callback, null, "com.android.shell");
            System.out.println(System.currentTimeMillis() % 100000 + " display " + id);
            Thread.sleep(period / 2);
            release.invoke(dm, callback);
            Thread.sleep(period - period / 2);
        }
    }
}
