package pt.efacec.es.evcsd.ui;

import java.awt.Image;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.Properties;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JPanel;

/** Headless schema and 640x480 rendering check, executable without JUnit. */
public final class UiPatchTest {
    private UiPatchTest() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 17) throw new IllegalArgumentException("17 preview paths are required");
        require(ConnectorImages.resourcesAvailable(), "connector image resources");
        verifyLogoResource();
        verifyAkkuboostConfiguration();
        verifyDecoder();
        verifyAcKeepsChargingDuringDcBlock();
        verifyFreshIdleEndsSession();
        verifyCardStopConfirmation(args[13]);
        render(args[0], 0);
        render(args[1], 1);
        render(args[2], 2);
        render(args[3], 3);
        renderPanel(new MainMenuPanel("", false, false, false,
            false, false, false, true, true, true, false), args[4]);
        renderPanel(new MultipleChargingPanel(true, true, true,
            false, false, true, false, false, false, 43), args[5]);
        renderLogoPanel(new WaitingForCard(null), args[6]);
        renderIdleFallback(args[7]);
        renderSparsePanel(new CCSNotChargingPanel(null), args[8]);
        renderSparsePanel(new PrepareCCSChargePanel(), args[9]);
        renderSparsePanel(new PrepareChademoChargePanel(), args[10]);
        renderSparsePanel(new PrepareACChargePanel(43), args[11]);
        renderRemoteStartedOverview(args[12]);
        verifyAutoCharge(args);
        System.out.println("UI tests passed; 17 previews rendered at 640x480");
    }

    private static void verifyLogoResource() throws Exception {
        InputStream in = UiPatchTest.class.getResourceAsStream(
            "/pt/efacec/es/evcsd/ui/sgs-logo.png");
        require(in != null, "SGS logo resource");
        try {
            BufferedImage logo = ImageIO.read(in);
            require(logo != null, "SGS logo must be decodable");
            require(logo.getWidth() == 420 && logo.getHeight() == 108,
                "SGS logo dimensions");
        } finally {
            in.close();
        }
    }

    private static void verifyAkkuboostConfiguration() throws Exception {
        require("AKKUBOOST".equals(WaitingForCardChargingTimer.AKKUBOOST_LABEL),
            "Akkuboost dashboard label");

        String dashboardUrl = System.getProperty("dashboard.akkuboost.url");
        String legacyUrl = System.getProperty("evcc.url");
        String configPath = System.getProperty("qc45.integration.config");
        File config = File.createTempFile("qc45-dashboard-test-", ".properties");
        try {
            System.clearProperty("dashboard.akkuboost.url");
            System.clearProperty("evcc.url");
            System.setProperty("qc45.integration.config", config.getAbsolutePath());

            Properties properties = new Properties();
            properties.setProperty("dashboard.akkuboost.url", "http://192.0.2.131:7070");
            FileOutputStream output = new FileOutputStream(config);
            try {
                properties.store(output, "UI configuration test");
            } finally {
                output.close();
            }
            require("http://192.0.2.131:7070".equals(
                WaitingForCardChargingTimer.configuredAkkuboostUrl()),
                "external Akkuboost URL configuration");

            System.setProperty("dashboard.akkuboost.url", "http://192.0.2.132:7070");
            require("http://192.0.2.132:7070".equals(
                WaitingForCardChargingTimer.configuredAkkuboostUrl()),
                "Akkuboost URL system-property override");
            System.clearProperty("dashboard.akkuboost.url");

            System.setProperty("qc45.integration.config",
                config.getAbsolutePath() + ".missing");
            require("http://10.0.20.131:7070".equals(
                WaitingForCardChargingTimer.configuredAkkuboostUrl()),
                "bundled Akkuboost URL fallback");
        } finally {
            restoreProperty("dashboard.akkuboost.url", dashboardUrl);
            restoreProperty("evcc.url", legacyUrl);
            restoreProperty("qc45.integration.config", configPath);
            config.delete();
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    private static void verifyDecoder() {
        int[] raw = telemetry(0);
        LoadBalancingTelemetry data = LoadBalancingTelemetry.decode(raw);
        require(data.activeDcConnector == 2, "active DC connector");
        require(data.dcActualKw == 17 && data.acActualKw == 11, "actual power");
        require(data.dcEffectiveKw == 17 && data.acEffectiveKw == 13, "effective power");
        require(data.totalActualKw() == 28, "total power");
        require(data.totalEnergyWh() == 17600L, "total energy");
        require(data.demandTransfer(), "demand transfer flag");
        require(!data.evccControlsDc(), "DC must render autonomous before an evcc write");
        require(!data.evccControlsAc(), "AC must render autonomous before an evcc write");

        raw = telemetry(0);
        raw[1] = LoadBalancingTelemetry.FLAG_BLOCKED
            | LoadBalancingTelemetry.FLAG_STARTUP
            | LoadBalancingTelemetry.FLAG_CONFIGURATION
            | LoadBalancingTelemetry.FLAG_EVCC_DC;
        data = LoadBalancingTelemetry.decode(raw);
        require(data.blocked(), "configuration block");
        require(data.has(LoadBalancingTelemetry.FLAG_CONFIGURATION),
            "configuration flag");
        require(data.evccControlsDc(), "DC evcc control flag must decode");
        require(!data.evccControlsAc(), "AC must remain autonomous independently");

        raw = telemetry(0, true);
        data = LoadBalancingTelemetry.decode(raw);
        require(data.remoteStarted(), "RemoteStart flag must decode");

        raw[0] = 99;
        try {
            LoadBalancingTelemetry.decode(raw);
            throw new AssertionError("unknown schema version accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static void verifyAcKeepsChargingDuringDcBlock() throws Exception {
        InACChargingPanel panel = new InACChargingPanel(22, 0, 0, false, false);
        try {
            int[] raw = telemetry(1);
            require(raw[12] == 11, "blocked DC must not erase measured AC power");
            LoadBalancingTelemetry data = LoadBalancingTelemetry.decode(raw);
            Method header = WaitingForCardChargingTimer.class.getDeclaredMethod(
                "headerStatus", LoadBalancingTelemetry.class);
            header.setAccessible(true);
            require("AC LÄDT".equals(header.invoke(panel, data)),
                "AC must remain visibly charging when only the DC regulator is blocked");
        } finally {
            panel.stop();
        }
    }

    private static void verifyFreshIdleEndsSession() throws Exception {
        InCCSChargingPanel panel = new InCCSChargingPanel(0, 0, false, false);
        try {
            AlpitronicSessionState.markCharging();
            new pt.efacec.es.evcsd.ui.info.ChargeInfo(true);
            int[] raw = telemetry(0, true);
            raw[1] = LoadBalancingTelemetry.FLAG_REMOTE_START;
            setLong(panel, "lastBalancingDataFetch", System.currentTimeMillis());
            set(panel, "lastBalancingData", LoadBalancingTelemetry.decode(raw));
            Method session = WaitingForCardChargingTimer.class.getDeclaredMethod(
                "isChargingSession");
            session.setAccessible(true);
            require(!((Boolean)session.invoke(panel)).booleanValue(),
                "fresh idle telemetry must override stale charging markers");
        } finally {
            panel.stop();
            AlpitronicSessionState.markIdle();
            new pt.efacec.es.evcsd.ui.info.ChargeInfo(false);
        }
    }

    private static void render(String path, int safetyState) throws Exception {
        InCCSChargingPanel panel = new InCCSChargingPanel(0, 0, false, false);
        try {
            setLong(panel, "lastBalancingDataFetch", System.currentTimeMillis());
            set(panel, "lastBalancingData", LoadBalancingTelemetry.decode(telemetry(safetyState)));
            set(panel, "lastBatterySoc", Integer.valueOf(64));

            Method render = WaitingForCardChargingTimer.class.getDeclaredMethod("renderChargePage");
            render.setAccessible(true);
            ImageIcon icon = (ImageIcon)render.invoke(panel);
            Image source = icon.getImage();
            BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = image.createGraphics();
            graphics.drawImage(source, 0, 0, null);
            graphics.dispose();
            writeAndVerify(image, path);
        } finally {
            panel.stop();
        }
    }

    private static void renderPanel(JPanel panel, String path) throws Exception {
        panel.setSize(640, 480);
        BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        panel.paint(graphics);
        graphics.dispose();
        writeAndVerify(image, path);
    }

    private static void verifyCardStopConfirmation(String path) throws Exception {
        InCCSChargingPanel panel = new InCCSChargingPanel(0, 0, false, false);
        InCCSChargingPanel afterCard = null;
        try {
            Method pending = WaitingForCardChargingTimer.class.getDeclaredMethod(
                "showStopConfirmation");
            pending.setAccessible(true);
            setLong(panel, "lastBalancingDataFetch", System.currentTimeMillis());
            set(panel, "lastBalancingData", LoadBalancingTelemetry.decode(telemetry(0)));

            panel.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, true));
            require(!((Boolean)pending.invoke(panel)).booleanValue(),
                "initial loggedIn=true must still show the dashboard");

            panel.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, false));
            require(!((Boolean)pending.invoke(panel)).booleanValue(),
                "logged-out charging must show the dashboard");

            // Main creates a fresh panel for the next state message.
            afterCard = new InCCSChargingPanel(0, 0, false, false);
            setLong(afterCard, "lastBalancingDataFetch", System.currentTimeMillis());
            set(afterCard, "lastBalancingData", LoadBalancingTelemetry.decode(telemetry(0)));
            afterCard.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, true));
            require(((Boolean)pending.invoke(afterCard)).booleanValue(),
                "matching card must show stop option across panel replacement");
            Method render = WaitingForCardChargingTimer.class.getDeclaredMethod(
                "renderChargePage");
            render.setAccessible(true);
            ImageIcon icon = (ImageIcon)render.invoke(afterCard);
            BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = image.createGraphics();
            graphics.drawImage(icon.getImage(), 0, 0, null);
            graphics.dispose();
            require(stopRedPixels(image) > 1000,
                "matching card must render the red stop softkey");
            writePreview(image, path);

            afterCard.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, false));
            require(!((Boolean)pending.invoke(afterCard)).booleanValue(),
                "logout must return to dashboard");
            afterCard.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, true));
            set(afterCard, "lastBalancingData", LoadBalancingTelemetry.decode(telemetry(0, true)));
            require(!((Boolean)pending.invoke(afterCard)).booleanValue(),
                "RemoteStart must retain its app-only stop path");
            setLong(afterCard, "lastBalancingDataFetch", System.currentTimeMillis() - 3000L);
            require(!((Boolean)pending.invoke(afterCard)).booleanValue(),
                "stale telemetry must not offer an unverified local stop");

            afterCard.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(false, false));
            afterCard.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, true));
            setLong(afterCard, "lastBalancingDataFetch", System.currentTimeMillis());
            set(afterCard, "lastBalancingData", LoadBalancingTelemetry.decode(telemetry(0)));
            require(!((Boolean)pending.invoke(afterCard)).booleanValue(),
                "new charging session must not inherit the stop option");
        } finally {
            panel.stop();
            if (afterCard != null) afterCard.stop();
            panel.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(false, false));
        }
    }

    private static BufferedImage autoChargeView(AutoChargeControls controls, String background) throws Exception {
        BufferedImage image = ImageIO.read(new File(background));
        java.awt.Graphics2D g = image.createGraphics();
        controls.paint(g);
        g.dispose();
        return image;
    }

    private static void press(AutoChargeControls controls, int key, long now) {
        require(controls.handleKey(KeyEvent.KEY_PRESSED, key, now), "button press");
        require(controls.handleKey(KeyEvent.KEY_RELEASED, key, now), "button release");
    }

    private static void verifyAutoCharge(String[] paths) throws Exception {
        LoadBalancingTelemetry data = LoadBalancingTelemetry.decode(telemetry(0, true));
        require(AutoChargeControls.available(0, data) && AutoChargeControls.available(2, data),
            "CCS overview and shared timer");
        require(!AutoChargeControls.available(1, data) && !AutoChargeControls.available(3, data),
            "do not intercept CHAdeMO or AC keys");
        int[] raw = telemetry(0, true);
        raw[2] = 1;
        require(!AutoChargeControls.available(0, LoadBalancingTelemetry.decode(raw)), "no CHAdeMO stop");
        AutoChargeControls controls = new AutoChargeControls();
        controls.setSize(640, 480);
        byte[] ticket = new byte[19];
        ticket[0] = 65;
        ticket[1] = 1;
        ticket[2] = 1;
        long now = System.nanoTime();
        for (byte[] reply : new byte[][] { null, {65, 1, 0}, {65, 1, 1}, {(byte)193, 1} }) {
            controls.update(reply, data, now);
            require(!controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F2, now),
                "remote flag alone or incompatible server must not intercept keys");
        }
        controls.update(ticket, data, now);
        require(!controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F3, now), "other keys pass through");
        press(controls, KeyEvent.VK_F1, now);
        BufferedImage normal = autoChargeView(controls, paths[0]);
        require(stopRedPixels(normal) == 0, "upper left alone cannot stop");
        writeAndVerify(normal, paths[14]);
        controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F2, now);
        controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F2, now);
        BufferedImage prompt = autoChargeView(controls, paths[0]);
        require(stopRedPixels(prompt) > 1000, "red AutoCharge confirmation");
        writePreview(prompt, paths[15]);
        press(controls, KeyEvent.VK_F1, now); // chord while right is still held
        controls.handleKey(KeyEvent.KEY_RELEASED, KeyEvent.VK_F2, now);
        require(stopRedPixels(autoChargeView(controls, paths[0])) > 1000, "release first key before confirming");
        press(controls, KeyEvent.VK_F2, now);
        require(stopRedPixels(autoChargeView(controls, paths[0])) == 0, "right cancels");
        press(controls, KeyEvent.VK_F2, now);
        byte[] other = ticket.clone();
        other[18] = 7;
        controls.update(other, data, now);
        require(stopRedPixels(autoChargeView(controls, paths[0])) == 0, "new transaction cancels");
        press(controls, KeyEvent.VK_F2, now);
        controls.update(null, null, now);
        require(!controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F1, now), "no stale stop");
        controls.update(ticket, data, now);
        require(!controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F2, now + 2500000001L),
            "old sample cannot open prompt");
        press(controls, KeyEvent.VK_F2, now);
        for (int i = 1; i <= 10; i++) controls.update(ticket, data, now + i * 1000000000L);
        require(stopRedPixels(autoChargeView(controls, paths[0])) == 0, "ten second timeout");
        verifyConfirmedStop(paths, data, ticket);
    }

    private static void verifyConfirmedStop(String[] paths, LoadBalancingTelemetry data, byte[] ticket)
            throws Exception {
        String oldPort = System.getProperty("qc45.modbus.port");
        ServerSocket local = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        local.setSoTimeout(2000);
        try {
            System.setProperty("qc45.modbus.port", String.valueOf(local.getLocalPort()));
            AutoChargeControls controls = new AutoChargeControls();
            controls.setSize(640, 480);
            long now = System.nanoTime();
            controls.update(ticket, data, now);
            press(controls, KeyEvent.VK_F2, now);
            autoChargeView(controls, paths[0]);
            press(controls, KeyEvent.VK_F1, now);
            press(controls, KeyEvent.VK_F1, now);
            Socket socket = local.accept();
            try {
                socket.setSoTimeout(2000);
                byte[] frame = new byte[26];
                new DataInputStream(socket.getInputStream()).readFully(frame);
                require(frame[4] == 0 && frame[5] == 20 && frame[6] == 1, "local Modbus header");
                byte[] expected = ticket.clone();
                expected[2] = 3;
                require(Arrays.equals(expected, Arrays.copyOfRange(frame, 7, 26)), "only confirmed offer sent");
                socket.getOutputStream().write(new byte[] { frame[0], frame[1], 0, 0, 0, 4, 1, 65, 1, 2 });
                require(socket.getInputStream().read() == -1, "single request per connection");
            } finally { socket.close(); }
            local.setSoTimeout(150);
            try { local.accept().close(); throw new AssertionError("duplicate stop"); }
            catch (java.net.SocketTimeoutException expected) {}
            javax.swing.SwingUtilities.invokeAndWait(new Runnable() { public void run() {} });
            require(!controls.handleKey(KeyEvent.KEY_PRESSED, KeyEvent.VK_F2, now), "no second request");
            writeAndVerify(autoChargeView(controls, paths[0]), paths[16]);
        } finally {
            local.close();
            restoreProperty("qc45.modbus.port", oldPort);
        }
    }

    private static void renderRemoteStartedOverview(String path) throws Exception {
        WaitingForCardChargingTimer panel = new WaitingForCardChargingTimer();
        try {
            setLong(panel, "lastBalancingDataFetch", System.currentTimeMillis());
            set(panel, "lastBalancingData", LoadBalancingTelemetry.decode(telemetry(0, true)));
            set(panel, "lastBatterySoc", Integer.valueOf(64));
            panel.setInfo(new pt.efacec.es.evcsd.ui.info.ChargeInfo(true, true));

            Method render = WaitingForCardChargingTimer.class.getDeclaredMethod("renderChargePage");
            render.setAccessible(true);
            ImageIcon icon = (ImageIcon)render.invoke(panel);
            BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = image.createGraphics();
            graphics.drawImage(icon.getImage(), 0, 0, null);
            graphics.dispose();

            require(stopRedPixels(image) < 20,
                "RemoteStart must not render the RFID stop overlay");
            writeAndVerify(image, path);
        } finally {
            panel.stop();
        }
    }

    private static int stopRedPixels(BufferedImage image) {
        int count = 0;
        for (int y = 128; y < 190; y++) {
            for (int x = 18; x < 208; x++) {
                int rgb = image.getRGB(x, y);
                int red = (rgb >> 16) & 0xff;
                int green = (rgb >> 8) & 0xff;
                int blue = rgb & 0xff;
                if (red > 120 && green < 70 && blue < 70) count++;
            }
        }
        return count;
    }

    private static void renderSparsePanel(JPanel panel, String path) throws Exception {
        panel.setSize(640, 480);
        BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        panel.paint(graphics);
        graphics.dispose();
        require(image.getWidth() == 640 && image.getHeight() == 480,
            "preview dimensions");
        require(nonBackgroundPixels(image) > 10000,
            "sparse preview is unexpectedly blank");
        File output = new File(path);
        File parent = output.getParentFile();
        if (parent != null) parent.mkdirs();
        ImageIO.write(image, "png", output);
    }

    private static void renderLogoPanel(JPanel panel, String path) throws Exception {
        panel.setSize(640, 480);
        BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        panel.paint(graphics);
        graphics.dispose();
        writeAndVerifyLogo(image, path);
    }

    private static void renderIdleFallback(String path) throws Exception {
        InCCSChargingPanel panel = new InCCSChargingPanel(0, 0, false, false);
        try {
            Method render = WaitingForCardChargingTimer.class.getDeclaredMethod("renderIdlePage");
            render.setAccessible(true);
            ImageIcon icon = (ImageIcon)render.invoke(panel);
            BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = image.createGraphics();
            graphics.drawImage(icon.getImage(), 0, 0, null);
            graphics.dispose();
            writeAndVerifyLogo(image, path);
        } finally {
            panel.stop();
        }
    }

    private static void writeAndVerifyLogo(BufferedImage image, String path) throws Exception {
        int lightPixels = 0;
        for (int y = 141; y < 242; y++) {
            for (int x = 110; x < 530; x++) {
                int rgb = image.getRGB(x, y);
                if (((rgb >> 16) & 0xff) > 220
                        && ((rgb >> 8) & 0xff) > 220
                        && (rgb & 0xff) > 220) lightPixels++;
            }
        }
        require(lightPixels > 1000, "SGS logo was not painted");
        require(image.getWidth() == 640 && image.getHeight() == 480, "preview dimensions");
        require(nonBackgroundPixels(image) > 10000, "logo preview is unexpectedly blank");
        writePreview(image, path);
    }

    private static void writeAndVerify(BufferedImage image, String path) throws Exception {
        require(image.getWidth() == 640 && image.getHeight() == 480, "preview dimensions");
        require(nonBackgroundPixels(image) > 30000, "preview is unexpectedly blank");
        writePreview(image, path);
    }

    private static void writePreview(BufferedImage image, String path) throws Exception {
        File output = new File(path);
        File parent = output.getParentFile();
        if (parent != null) parent.mkdirs();
        ImageIO.write(image, "png", output);
    }

    private static int[] telemetry(int safetyState) {
        return telemetry(safetyState, false);
    }

    private static int[] telemetry(int safetyState, boolean remoteStarted) {
        int flags = LoadBalancingTelemetry.FLAG_DC_SESSION
            | LoadBalancingTelemetry.FLAG_AC_SESSION
            | LoadBalancingTelemetry.FLAG_DC_FLOW
            | LoadBalancingTelemetry.FLAG_AC_FLOW
            | LoadBalancingTelemetry.FLAG_DEMAND_TRANSFER;
        if (safetyState == 1) {
            flags = LoadBalancingTelemetry.FLAG_DC_SESSION
                | LoadBalancingTelemetry.FLAG_AC_SESSION
                | LoadBalancingTelemetry.FLAG_BLOCKED
                | LoadBalancingTelemetry.FLAG_FAILBACK;
        } else if (safetyState == 2) {
            flags = LoadBalancingTelemetry.FLAG_DC_SESSION
                | LoadBalancingTelemetry.FLAG_AC_SESSION
                | LoadBalancingTelemetry.FLAG_BLOCKED
                | LoadBalancingTelemetry.FLAG_STARTUP
                | LoadBalancingTelemetry.FLAG_CONFIGURATION;
        } else if (safetyState == 3) {
            flags = LoadBalancingTelemetry.FLAG_DC_SESSION
                | LoadBalancingTelemetry.FLAG_BLOCKED
                | LoadBalancingTelemetry.FLAG_LIMIT_MISMATCH;
        }
        if (remoteStarted) flags |= LoadBalancingTelemetry.FLAG_REMOTE_START;
        boolean blocked = safetyState != 0;
        return new int[] {
            LoadBalancingTelemetry.VERSION, flags, 2,
            blocked ? 0 : 17, 50, 17, blocked ? 0 : 50, blocked ? 0 : 17,
            78, 754, 0, 12400,
            safetyState == 1 ? 11 : blocked ? 0 : 11,
            43, 13, blocked ? 0 : 43, blocked ? 0 : 13,
            302, 0, 5200
        };
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = WaitingForCardChargingTimer.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void setLong(Object target, String name, long value) throws Exception {
        Field field = WaitingForCardChargingTimer.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setLong(target, value);
    }

    private static int nonBackgroundPixels(BufferedImage image) {
        int background = image.getRGB(0, 479);
        int count = 0;
        for (int y = 0; y < image.getHeight(); y += 2) {
            for (int x = 0; x < image.getWidth(); x += 2) {
                if (image.getRGB(x, y) != background) count++;
            }
        }
        return count * 4;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
