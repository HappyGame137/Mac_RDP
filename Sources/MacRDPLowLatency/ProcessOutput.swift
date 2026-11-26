import Foundation

enum ProcessOutput {
    static func capture(
        _ path: String,
        _ arguments: [String],
        includingStandardError: Bool = true
    ) throws -> (text: String, status: Int32) {
        let process = Process()
        let pipe = Pipe()
        process.executableURL = URL(fileURLWithPath: path)
        process.arguments = arguments
        process.standardOutput = pipe
        process.standardError = includingStandardError ? pipe : FileHandle.nullDevice

        try process.run()
        let reader = pipe.fileHandleForReading
        let output = Result { try reader.readToEnd() }
        try? reader.close()
        process.waitUntilExit()
        return (String(decoding: try output.get() ?? Data(), as: UTF8.self), process.terminationStatus)
    }
}
