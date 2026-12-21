import AideShared
import SwiftUI

private struct Workbench: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        return MainViewControllerKt.MainViewController(documents: documents.path)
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
