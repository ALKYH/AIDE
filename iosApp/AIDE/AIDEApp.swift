import AideShared
import SwiftUI

private struct Workbench: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        #if targetEnvironment(simulator)
        let initialPage = ProcessInfo.processInfo.environment["AIDE_START_PAGE"] ?? "Editor"
        #else
        let initialPage = "Editor"
        #endif
        return MainViewControllerKt.MainViewController(documents: documents.path, initialPage: initialPage)
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@main
struct AIDEApp: App {
    var body: some Scene {
        WindowGroup {
            Workbench().ignoresSafeArea()
        }
    }
}
