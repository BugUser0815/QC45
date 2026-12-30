package pt.efacec.es.evcsd.ui;

import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.Arrays;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import static pt.efacec.es.evcsd.ui.AlpitronicPanel.*;
import static pt.efacec.es.evcsd.ui.WaitingForCardChargingTimer.dashboardProperty;
import static pt.efacec.es.evcsd.ui.WaitingForCardChargingTimer.drawStopSoftKey;
import static pt.efacec.es.evcsd.ui.WaitingForCardChargingTimer.exchange;
import static pt.efacec.es.evcsd.ui.WaitingForCardChargingTimer.formatDuration;
import static pt.efacec.es.evcsd.ui.WaitingForCardChargingTimer.formatEnergy;
import static pt.efacec.es.evcsd.ui.WaitingForCardChargingTimer.textAA;

/** Above the dashboard, below the safety overlay. Interaction state belongs to the EDT. */
final class AutoChargeControls extends JPanel implements KeyEventDispatcher {
    private static final long serialVersionUID = 1L;
    private static final long FRESH_NS = 2500000000L, CONFIRM_NS = 10000000000L;
    private static final byte FUNCTION = 65, VERSION = 1, OFFER = 1, REQUESTED = 2, CONFIRM = 3;
    private static final String KEY_PROPERTY = "dashboard.autocharge.keys";
    private static final int[] KEYS = keys();

    private LoadBalancingTelemetry data;
    private byte[] ticket;
    private long sample, opened, errorUntil;
    private boolean confirming, painted, requested, sending;
    private int held;

    AutoChargeControls() { setOpaque(false); }

    static boolean available(int panel, LoadBalancingTelemetry data) {
        return KEYS.length > 0 && (panel == 0 || panel == 2) && data != null
            && data.dcSession() && data.activeDcConnector == 2;
    }

    private static int[] keys() {
        String value = System.getProperty(KEY_PROPERTY);
        if (value == null) value = dashboardProperty(KEY_PROPERTY);
        if (value == null) return new int[] { KeyEvent.VK_F1, KeyEvent.VK_F2,
            KeyEvent.VK_1, KeyEvent.VK_2, KeyEvent.VK_NUMPAD1, KeyEvent.VK_NUMPAD2 };
        String[] parts = value.split(",", -1);
        if (parts.length == 2) {
            try {
                int left = Integer.parseInt(parts[0].trim()), right = Integer.parseInt(parts[1].trim());
                if (left > 0 && right > 0 && left != right) return new int[] { left, right };
            } catch (NumberFormatException ignored) {}
        }
        return new int[0];
    }

    // User-defined Modbus function. Never send a stop to a configured network host.
    static byte[] query() {
        if (!"127.0.0.1".equals(System.getProperty("qc45.modbus.host", "127.0.0.1"))) return null;
        try { return exchange("127.0.0.1", new byte[] { FUNCTION, VERSION, 0 }); }
        catch (Exception offline) { return null; }
    }

    private static boolean matches(byte[] reply, byte code, int size) {
        return reply != null && reply.length == size && reply[0] == FUNCTION
            && reply[1] == VERSION && reply[2] == code;
    }

    void update(byte[] reply, LoadBalancingTelemetry next, long time) {
        boolean active = isEnabled() && available(2, next) && System.nanoTime() - time <= FRESH_NS;
        byte[] offer = active && matches(reply, OFFER, 19) ? reply : null;
        requested = active && matches(reply, REQUESTED, 3);
        if (offer == null || !Arrays.equals(ticket, offer) || time - sample > FRESH_NS
                || time - opened >= CONFIRM_NS) {
            confirming = painted = false;
            if (offer == null && !requested) held = 0;
        }
        data = active ? next : null;
        ticket = offer;
        sample = time;
        repaint();
    }

    public void addNotify() {
        super.addNotify();
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this);
    }

    public void removeNotify() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this);
        update(null, null, 0L);
        super.removeNotify();
    }

    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) update(null, null, 0L);
    }

    public boolean dispatchKeyEvent(KeyEvent event) {
        if (!isShowing() || !isEnabled() || event.isConsumed() || event.getModifiersEx() != 0
                || event.getComponent() == null) return false;
        java.awt.Window window = SwingUtilities.getWindowAncestor(this);
        if (event.getComponent() != window && SwingUtilities.getWindowAncestor(event.getComponent()) != window)
            return false;
        if (!handleKey(event.getID(), event.getKeyCode(), System.nanoTime())) return false;
        event.consume();
        return true;
    }

    boolean handleKey(int type, int code, long now) {
        if (type == KeyEvent.KEY_RELEASED && held != 0 && held == code) {
            held = 0;
            return true;
        }
        if (ticket == null || now - sample > FRESH_NS) return false;
        if (type == KeyEvent.KEY_TYPED) return held != 0;
        int side = -1;
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i] == code) side = i % 2;
        if (side < 0) return false;
        if (type == KeyEvent.KEY_RELEASED) return true;
        if (type != KeyEvent.KEY_PRESSED || held != 0 || sending || requested) return true;
        held = code;
        if (confirming && now - opened >= CONFIRM_NS) confirming = false;
        if (side == 1) {
            confirming = !confirming;
            opened = now;
            painted = false;
            errorUntil = 0;
        } else if (confirming && painted) {
            confirming = false;
            send(ticket, sample);
        }
        repaint();
        return true;
    }

    // One request per confirmation. Never block keyboard handling or auto-retry a lost reply.
    private void send(final byte[] offer, final long observed) {
        sending = true;
        Thread worker = new Thread("qc45-autocharge-stop") {
            public void run() {
                byte[] command = offer.clone();
                command[2] = CONFIRM;
                byte[] result = null;
                try {
                    if (System.nanoTime() - observed <= FRESH_NS)
                        result = exchange("127.0.0.1", command);
                } catch (Exception offline) { /* request status is unknown */ }
                final boolean accepted = matches(result, REQUESTED, 3);
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        sending = false;
                        if (Arrays.equals(ticket, offer)) {
                            ticket = null;
                            requested = accepted;
                            if (!accepted) errorUntil = System.nanoTime() + 4000000000L;
                            repaint();
                        }
                    }
                });
            }
        };
        worker.setDaemon(true);
        worker.start();
    }

    protected void paintComponent(Graphics graphics) {
        long now = System.nanoTime();
        if (data == null || now - sample > FRESH_NS) return;
        boolean error = errorUntil != 0 && now - errorUntil < 0;
        if (ticket == null && !requested && !sending && !error) return;
        Graphics2D g = (Graphics2D)graphics.create();
        textAA(g);
        if (confirming && now - opened < CONFIRM_NS) {
            drawConfirmation(g);
            painted = true;
        } else {
            boolean warning = getParent() instanceof AlpitronicChargingPanel
                && ((AlpitronicChargingPanel)getParent()).safetyMessageVisible();
            g.setColor(BG);
            g.fillRect(0, 444, 640, 36);
            g.setFont(font(Font.BOLD, 13));
            g.setColor(YELLOW);
            centered(g, requested ? "AutoCharge · CCS-Stopp angefordert"
                : sending ? "AutoCharge · CCS-Stopp wird gesendet …"
                : error ? "CCS-Stopp nicht bestätigt. Ladezustand prüfen."
                : "AutoCharge · CCS beenden: Taste oben rechts drücken", 320, warning ? 409 : 461);
        }
        g.dispose();
    }

    private void drawConfirmation(Graphics2D g) {
        g.setColor(BG);
        g.fillRect(0, 43, 640, 437);
        g.setColor(YELLOW);
        g.setFont(font(Font.BOLD, 16));
        centered(g, "AUTOCHARGE", 320, 74);
        g.setColor(PRIMARY);
        g.setFont(font(Font.BOLD, 27));
        centered(g, "CCS-Ladung beenden?", 320, 108);
        drawStopSoftKey(g, "CCS-LADUNG", "BEENDEN");
        g.setColor(PANEL);
        g.fillRect(432, 128, 190, 62);
        g.setColor(SECONDARY);
        g.drawLine(626, 149, 635, 159);
        g.drawLine(635, 159, 626, 169);
        g.setStroke(new java.awt.BasicStroke(1.0f));
        g.drawRect(432, 128, 190, 62);
        g.setFont(font(Font.BOLD, 16));
        centered(g, "ZURÜCK", 527, 165);
        g.setColor(PRIMARY);
        g.setFont(font(Font.BOLD, 21));
        centered(g, "Zum Beenden oben links drücken.", 320, 255);
        g.setFont(font(Font.PLAIN, 17));
        g.setColor(SECONDARY);
        centered(g, data.dcActualKw + " kW   ·   " + formatDuration(data.dcSeconds)
            + "   ·   " + formatEnergy(data.dcEnergyWh), 320, 299);
        if (data.acSession()) {
            g.setColor(YELLOW);
            centered(g, "Die AC-Ladung bleibt unberührt.", 320, 363);
        }
        g.setColor(DIVIDER);
        g.drawLine(0, 416, 640, 416);
        g.setColor(SECONDARY);
        g.setFont(font(Font.PLAIN, 13));
        centered(g, "Ohne Bestätigung läuft die Ladung weiter.", 320, 453);
    }
}
