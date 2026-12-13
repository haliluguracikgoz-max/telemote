import Foundation

/// Takes out of a MetricKit payload what may come from the app's memory before it leaves the
/// device (ADR 0004): the composed message of an exception reason and the arguments filled into
/// it. The format string, the exception type and name, the call stacks and the metrics stay; the
/// server also masks emails, addresses and tokens.
enum DiagnosticRedaction {
    /// Removed at every depth of the payload.
    static let removedKeys = ["composedMessage", "arguments"]

    /// `payload` (a `jsonRepresentation()`) without the removed keys; nil when it is not a JSON
    /// object. Walks the payload without recursion, since call stack trees nest deeply.
    static func redacted(_ payload: Data) -> Data? {
        let object = try? JSONSerialization.jsonObject(with: payload, options: [.mutableContainers])
        guard let root = object as? NSMutableDictionary else { return nil }
        var pending: [Any] = [root]
        while let item = pending.popLast() {
            if let dictionary = item as? NSMutableDictionary {
                dictionary.removeObjects(forKeys: removedKeys)
                pending.append(contentsOf: dictionary.allValues)
            } else if let array = item as? NSArray {
                pending.append(contentsOf: array.map { $0 })
            }
        }
        return try? JSONSerialization.data(withJSONObject: root)
    }
}
