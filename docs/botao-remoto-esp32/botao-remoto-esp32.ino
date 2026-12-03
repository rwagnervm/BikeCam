// Botão remoto BLE para o BikeCam (ESP32-C6, ou qualquer ESP32 com BLE).
//
// Arduino IDE com o core "esp32" da Espressif 3.x (placa "ESP32C6 Dev Module").
// Ligação: um botão entre BUTTON_PIN e GND (usa o pull-up interno). Na ESP32-C6-DevKitC o botão
// BOOT (GPIO 9) já serve para testar, e o LED RGB da placa (GPIO 8) mostra o estado.
//
// No app: menu → Sensores e botão BLE → Procurar sensores → "BikeCam Botão" → Adicionar.
//   aperto curto  -> inicia/para a gravação (celular ou GoPro)
//   aperto longo  -> foto (celular) ou HiLight (GoPro)
// O LED fica vermelho enquanto grava, azul piscando sem conexão e verde conectado.
//
// Protocolo (para quem quiser fazer outro botão):
//   serviço   b1ce0001-0000-4b1c-8a3e-62696b65636d (anunciado)
//   botão     b1ce0002-…  notify, 1 byte: 0x01 = gravar/parar, 0x02 = foto/HiLight
//   estado    b1ce0003-…  write, 1 byte escrito pelo app: 1 = gravando, 0 = parado

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLE2902.h>

#define SERVICE_UUID "b1ce0001-0000-4b1c-8a3e-62696b65636d"
#define BUTTON_UUID  "b1ce0002-0000-4b1c-8a3e-62696b65636d"
#define STATE_UUID   "b1ce0003-0000-4b1c-8a3e-62696b65636d"

const int BUTTON_PIN = 9;               // BOOT na ESP32-C6-DevKitC
const unsigned long DEBOUNCE_MS = 30;
const unsigned long LONG_PRESS_MS = 700;

BLEServer *server;
BLECharacteristic *buttonChar;
volatile bool connected = false;
volatile bool recording = false;

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *) override { connected = true; }
  void onDisconnect(BLEServer *) override {
    connected = false;
    recording = false;
    BLEDevice::startAdvertising();  // volta a ficar visível para o app reconectar
  }
};

class StateCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    String v = c->getValue();
    if (v.length() > 0) recording = v[0] != 0;
  }
};

void setLed(uint8_t r, uint8_t g, uint8_t b) {
#ifdef RGB_BUILTIN
  rgbLedWrite(RGB_BUILTIN, r, g, b);
#elif defined(LED_BUILTIN)
  digitalWrite(LED_BUILTIN, (r || g || b) ? HIGH : LOW);
#endif
}

void send(uint8_t code) {
  if (!connected) return;
  buttonChar->setValue(&code, 1);
  buttonChar->notify();
}

void setup() {
  pinMode(BUTTON_PIN, INPUT_PULLUP);
#if !defined(RGB_BUILTIN) && defined(LED_BUILTIN)
  pinMode(LED_BUILTIN, OUTPUT);
#endif

  BLEDevice::init("BikeCam Botão");
  server = BLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  BLEService *service = server->createService(SERVICE_UUID);

  buttonChar = service->createCharacteristic(BUTTON_UUID, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
  buttonChar->addDescriptor(new BLE2902());

  BLECharacteristic *stateChar = service->createCharacteristic(
      STATE_UUID, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  stateChar->setCallbacks(new StateCallbacks());

  service->start();
  BLEAdvertising *adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);  // o app procura por este serviço
  adv->setScanResponse(true);         // o nome vai na resposta do scan
  BLEDevice::startAdvertising();
}

void loop() {
  static bool lastLevel = HIGH;
  static unsigned long changedAt = 0;
  static unsigned long pressedAt = 0;
  static bool pressed = false;
  static bool longSent = false;

  bool level = digitalRead(BUTTON_PIN);
  unsigned long now = millis();
  if (level != lastLevel) {
    lastLevel = level;
    changedAt = now;
  }
  if (now - changedAt > DEBOUNCE_MS) {
    if (level == LOW && !pressed) {          // apertou
      pressed = true;
      longSent = false;
      pressedAt = now;
    } else if (level == LOW && pressed && !longSent && now - pressedAt >= LONG_PRESS_MS) {
      longSent = true;                       // aperto longo: dispara sem esperar soltar
      send(0x02);
    } else if (level == HIGH && pressed) {   // soltou
      pressed = false;
      if (!longSent) send(0x01);
    }
  }

  if (!connected) {
    bool on = (now / 500) % 2 == 0;
    setLed(0, 0, on ? 40 : 0);
  } else if (recording) {
    setLed(60, 0, 0);
  } else {
    setLed(0, 40, 0);
  }
  delay(5);
}
