package org.example;
import com.fazecast.jSerialComm.SerialPort;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.database.*;

import java.io.FileInputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Scanner;

public class Main {

    private static final String PORT_NAME = "COM3";
    private static final int BAUD_RATE = 9600;

    private static final String SERVICE_ACCOUNT_PATH = "serviceAccountKey.json";
    private static final String DATABASE_URL =
            "https://arduino-scales-default-rtdb.europe-west1.firebasedatabase.app/";

    private static final String HISTORY_PATH = "arduino_weight_data";
    private static final String LATEST_PATH = "latest_weight";
    private static final String COMMAND_PATH = "commands/current";

    private static SerialPort serialPort;

    public static void main(String[] args) {
        try {
            printHeader();

            initFirebase();
            showAvailablePorts();

            serialPort = openSerialPort();

            if (serialPort == null) {
                System.out.println("Порт не открыт. Проверь COM-порт.");
                return;
            }

            listenFirebaseCommands();
            readArduinoData(serialPort);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void printHeader() {
        System.out.println("Arduino Scale Server");
        System.out.println("Serial Port -> Firebase -> Flutter");
        System.out.println();
    }

    private static void initFirebase() throws Exception {
        FileInputStream serviceAccount = new FileInputStream(SERVICE_ACCOUNT_PATH);

        FirebaseOptions options = FirebaseOptions.builder()
                .setCredentials(GoogleCredentials.fromStream(serviceAccount))
                .setDatabaseUrl(DATABASE_URL)
                .build();

        if (FirebaseApp.getApps().isEmpty()) {
            FirebaseApp.initializeApp(options);
        }

        System.out.println("[OK] Firebase подключен");
    }

    private static void showAvailablePorts() {
        SerialPort[] ports = SerialPort.getCommPorts();

        System.out.println("Доступные COM-порты:");

        for (SerialPort port : ports) {
            System.out.println(port.getSystemPortName() + " - " + port.getDescriptivePortName());
        }

        System.out.println();
    }

    private static SerialPort openSerialPort() {
        SerialPort port = SerialPort.getCommPort(PORT_NAME);

        port.setBaudRate(BAUD_RATE);
        port.setComPortTimeouts(SerialPort.TIMEOUT_SCANNER, 0, 0);

        if (!port.openPort()) {
            return null;
        }

        System.out.println("[OK] Порт открыт: " + PORT_NAME);
        System.out.println("[INFO] Чтение данных началось");
        System.out.println();

        return port;
    }

    private static void readArduinoData(SerialPort port) {
        Scanner scanner = new Scanner(port.getInputStream());

        while (scanner.hasNextLine()) {
            String line = scanner.nextLine().trim();

            if (line.isEmpty()) {
                continue;
            }

            System.out.println("[ARDUINO] " + line);

            if (line.equals("SLEEP")) {
                updateStatus("SLEEP");
                continue;
            }

            if (line.equals("WAKE")) {
                updateStatus("WAKE");
                continue;
            }

            if (line.equals("TARE")) {
                updateStatus("TARE");
                continue;
            }

            if (line.startsWith("RAW:")) {
                SensorData data = parseArduinoLine(line);

                if (data != null) {
                    sendWeightToFirebase(data);
                }
            }
        }

        scanner.close();
        port.closePort();
    }

    private static SensorData parseArduinoLine(String line) {
        try {
            String[] parts = line.split("\\|");

            double raw = Double.parseDouble(
                    parts[0].replace("RAW:", "").trim()
            );

            double gram = Double.parseDouble(
                    parts[1].replace("GRAM:", "")
                            .replace("g", "")
                            .trim()
            );

            double calibration = Double.parseDouble(
                    parts[2].replace("CAL:", "").trim()
            );

            return new SensorData(raw, gram, calibration);

        } catch (Exception e) {
            System.out.println("[ERROR] Ошибка парсинга: " + line);
            return null;
        }
    }

    private static void sendWeightToFirebase(SensorData data) {
        Map<String, Object> map = new HashMap<>();

        map.put("raw", data.raw);
        map.put("gram", data.gram);
        map.put("calibration", data.calibration);
        map.put("status", "ACTIVE");
        map.put("localTime", getCurrentTime());
        map.put("timestamp", ServerValue.TIMESTAMP);

        FirebaseDatabase database = FirebaseDatabase.getInstance();

        database.getReference(HISTORY_PATH).push().setValueAsync(map);
        database.getReference(LATEST_PATH).setValueAsync(map);

        System.out.println("[FIREBASE] Вес отправлен: " + data.gram + " g");
        System.out.println();
    }

    private static void listenFirebaseCommands() {
        DatabaseReference commandRef = FirebaseDatabase
                .getInstance()
                .getReference(COMMAND_PATH);

        commandRef.addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                if (!snapshot.exists()) {
                    return;
                }

                Object value = snapshot.getValue();

                if (value == null) {
                    return;
                }

                String command = value.toString().trim();

                if (command.equals("NONE")) {
                    return;
                }

                sendCommandToArduino(command);

                commandRef.setValueAsync("NONE");
            }

            @Override
            public void onCancelled(DatabaseError error) {
                System.out.println("[ERROR] Firebase command error: " + error.getMessage());
            }
        });

        System.out.println("[OK] Прослушивание команд включено");
    }

    private static void sendCommandToArduino(String command) {
        try {
            if (serialPort == null || !serialPort.isOpen()) {
                System.out.println("[ERROR] Serial port закрыт");
                return;
            }

            OutputStream outputStream = serialPort.getOutputStream();

            String message = command + "\n";
            outputStream.write(message.getBytes());
            outputStream.flush();

            System.out.println("[COMMAND] Отправлено в Arduino: " + command);

        } catch (Exception e) {
            System.out.println("[ERROR] Не удалось отправить команду: " + command);
            e.printStackTrace();
        }
    }

    private static void updateStatus(String status) {
        Map<String, Object> map = new HashMap<>();

        map.put("status", status);
        map.put("localTime", getCurrentTime());
        map.put("timestamp", ServerValue.TIMESTAMP);

        FirebaseDatabase
                .getInstance()
                .getReference("scale_status")
                .setValueAsync(map);
    }

    private static String getCurrentTime() {
        DateTimeFormatter formatter =
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

        return LocalDateTime.now().format(formatter);
    }

    static class SensorData {
        double raw;
        double gram;
        double calibration;

        SensorData(double raw, double gram, double calibration) {
            this.raw = raw;
            this.gram = gram;
            this.calibration = calibration;
        }
    }
}