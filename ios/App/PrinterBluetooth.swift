import Foundation
import CoreBluetooth

// BLE transport only. The same page renderer and B3S protocol run in both clients.
final class PrinterBluetooth: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    private let service = CBUUID(string: "E7810A71-73AE-499D-8C15-FAA9AEF0C3F2")
    private let channel = CBUUID(string: "BEF8D6C9-9C21-4C9E-B632-BD58C1009F9F")
    var event: (([String: Any]) -> Void)?
    private var manager: CBCentralManager?
    private var devices: [String: CBPeripheral] = [:]
    private var current: CBPeripheral?
    private var pipe: CBCharacteristic?
    private var wantsScan = false
    private var timeout: DispatchWorkItem?
    private var tx = Data()
    private var reply: ((Any?, String?) -> Void)?
    private var waitingForWrite = false

    private func status(_ kind: String, _ message: String) {
        event?(["kind": kind, "note": message])
    }

    func search() {
        stop()
        wantsScan = true
        if let central = manager { centralManagerDidUpdateState(central) }
        else { manager = CBCentralManager(delegate: self, queue: .main) }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            guard wantsScan else { return }
            status("search", "Поиск B3S поблизости…")
            central.scanForPeripherals(withServices: nil,
                                       options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
            let timer = DispatchWorkItem { [weak self] in
                guard let self = self, self.wantsScan else { return }
                self.wantsScan = false
                self.manager?.stopScan()
                self.status("idle", self.devices.isEmpty ? "Нет устройств. Проверьте питание B3S." : "Выберите B3S из списка.")
            }
            timeout = timer
            DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: timer)
        case .unknown: break
        case .unauthorized: stop("Разрешите Bluetooth в настройках iPhone.")
        case .unsupported: stop("Bluetooth LE недоступен.")
        default: stop("Bluetooth недоступен. Включите Bluetooth и повторите поиск.")
        }
    }
    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard wantsScan else { return }
        let services = advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []
        let name = (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? peripheral.name ?? ""
        guard !name.isEmpty || services.contains(service) else { return }
        let id = peripheral.identifier.uuidString
        devices[id] = peripheral
        event?(["kind": "found", "id": id, "name": name.isEmpty ? "Niimbot" : name, "signal": RSSI.intValue])
    }
    func connect(_ id: String) {
        guard let central = manager, central.state == .poweredOn, let device = devices[id] else {
            stop("Повторите поиск B3S.")
            return
        }
        wantsScan = false
        central.stopScan()
        timeout?.cancel()
        current = device
        device.delegate = self
        central.connect(device, options: nil)
        let timer = DispatchWorkItem { [weak self] in
            self?.stop("Нет ответа B3S. Проверьте питание принтера.")
        }
        timeout = timer
        DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: timer)
    }
    func stop(_ reason: String? = nil) {
        timeout?.cancel()
        timeout = nil
        wantsScan = false
        if manager?.isScanning == true { manager?.stopScan() }
        if let device = current {
            device.delegate = nil
            current = nil
            if device.state != .disconnected { manager?.cancelPeripheralConnection(device) }
        }
        devices.removeAll()
        pipe = nil
        tx.removeAll()
        waitingForWrite = false
        let complete = reply
        reply = nil
        complete?(nil, reason ?? "Соединение закрыто.")
        if let reason = reason { status("idle", reason) }
    }
    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard peripheral === current else { return }
        peripheral.discoverServices([service])
    }
    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if peripheral === current { stop("Не удалось подключиться к принтеру.") }
    }
    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if peripheral === current { stop("Связь с принтером потеряна.") }
    }
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard peripheral === current else { return }
        guard error == nil, let svc = peripheral.services?.first(where: { $0.uuid == service }) else {
            stop("Сервис Niimbot не найден. Выберите B3S.")
            return
        }
        peripheral.discoverCharacteristics([channel], for: svc)
    }
    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === current else { return }
        guard error == nil, let ch = service.characteristics?.first(where: { $0.uuid == channel }),
              ch.properties.contains(.writeWithoutResponse) || ch.properties.contains(.write),
              ch.properties.contains(.notify) || ch.properties.contains(.indicate) else {
            stop("Нет канала обмена Niimbot.")
            return
        }
        peripheral.setNotifyValue(true, for: ch)
    }
    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === current, characteristic.uuid == channel else { return }
        guard error == nil, characteristic.isNotifying else { stop("Нет уведомлений B3S."); return }
        timeout?.cancel()
        pipe = characteristic
        event?(["kind":"ready", "name":peripheral.name ?? "Niimbot B3S"])
    }
    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === current, characteristic.uuid == channel else { return }
        guard error == nil, let data = characteristic.value else { stop("Ошибка чтения B3S."); return }
        event?(["kind":"data", "data":data.base64EncodedString()])
    }
    func write(_ data: Data, completion: @escaping (Any?, String?) -> Void) {
        guard pipe != nil, current?.state == .connected, reply == nil, data.count >= 7, data.count <= 262 else {
            completion(nil, "Канал печати недоступен.")
            return
        }
        tx = data
        reply = completion
        drain()
    }
    private func drain() {
        guard let p = current, let ch = pipe, reply != nil, !waitingForWrite else { return }
        let noResponse = ch.properties.contains(.writeWithoutResponse)
        let type: CBCharacteristicWriteType = noResponse ? .withoutResponse : .withResponse
        let limit = min(20, p.maximumWriteValueLength(for: type))
        guard limit > 0 else { stop("Ошибка размера пакета B3S."); return }
        while !tx.isEmpty {
            if noResponse && !p.canSendWriteWithoutResponse { return }
            let part = Data(tx.prefix(limit))
            tx.removeFirst(part.count)
            waitingForWrite = !noResponse
            p.writeValue(part, for: ch, type: type)
            if waitingForWrite { return }
        }
        let success = reply
        reply = nil
        success?(true, nil)
    }
    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        if peripheral === current { drain() }
    }
    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === current, characteristic === pipe else { return }
        guard error == nil else { stop("Ошибка передачи на принтер."); return }
        waitingForWrite = false
        drain()
    }
}
