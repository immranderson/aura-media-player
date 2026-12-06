import Darwin
import Foundation

struct LocalShareSocket {
    let directory: URL

    func request(_ command: String) throws -> Data? {
        let location = directory.appendingPathComponent("folder-control")
        let path: String
        do { path = try String(contentsOf: location, encoding: .utf8) }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return nil }
        guard path.hasPrefix("/tmp/aura-folder-"), path.hasSuffix("/control.sock") else { return nil }

        var address = sockaddr_un()
        let name = path.utf8CString
        guard name.count <= MemoryLayout.size(ofValue: address.sun_path) else {
            throw CocoaError(.fileReadInvalidFileName)
        }
        address.sun_family = sa_family_t(AF_UNIX)
        let length = MemoryLayout<sockaddr_un>.offset(of: \sockaddr_un.sun_path)! + name.count
        address.sun_len = UInt8(length)
        withUnsafeMutableBytes(of: &address.sun_path) { buffer in
            name.withUnsafeBytes { buffer.copyBytes(from: $0) }
        }

        let fd = socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else { throw socketError() }
        defer { close(fd) }
        var timeout = timeval(tv_sec: 3, tv_usec: 0)
        var ignoreSignal: Int32 = 1
        guard setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size)) == 0,
              setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size)) == 0,
              setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &ignoreSignal, socklen_t(MemoryLayout<Int32>.size)) == 0
        else { throw socketError() }

        let connected = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                connect(fd, $0, socklen_t(length))
            }
        }
        if connected < 0 && (errno == ENOENT || errno == ECONNREFUSED) { return nil }
        guard connected == 0 else { throw socketError() }

        try Data(command.utf8CString.map { UInt8(bitPattern: $0) }).withUnsafeBytes { buffer in
            var total = 0
            while total < buffer.count {
                let sent = Darwin.send(fd, buffer.baseAddress! + total, buffer.count - total, 0)
                if sent < 0 && errno == EINTR { continue }
                guard sent > 0 else { throw socketError() }
                total += sent
            }
        }
        guard shutdown(fd, SHUT_WR) == 0 else { throw socketError() }

        var chunk = [UInt8](repeating: 0, count: 4096)
        var response = Data()
        while response.count <= 262_144 {
            let received = recv(fd, &chunk, chunk.count, 0)
            if received < 0 && errno == EINTR { continue }
            if received == 0 { break }
            guard received > 0 else { throw socketError() }
            response.append(contentsOf: chunk.prefix(received))
        }
        let prefix = Data("ok\n".utf8)
        guard response.count <= 262_144, response.starts(with: prefix) else {
            throw HelperError("The running helper could not handle this request. Reopen Aura Share.")
        }
        return Data(response.dropFirst(prefix.count))
    }

    private func socketError() -> POSIXError {
        POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
    }
}
