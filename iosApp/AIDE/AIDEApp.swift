import AideShared
import SwiftUI
import UIKit

private struct Workbench: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let host = UIViewController()
        let widgets = StudioWidgets(host: host)
        #if targetEnvironment(simulator)
        let initialPage = ProcessInfo.processInfo.environment["AIDE_START_PAGE"] ?? "Default"
        let fixtureToken = ProcessInfo.processInfo.environment["AIDE_FIXTURE_TOKEN"] ?? ""
        #else
        let initialPage = "Default"
        let fixtureToken = ""
        #endif
        let compose = MainViewControllerKt.MainViewController(documents: documents.path,
            initialPage: initialPage, widgets: widgets, fixtureToken: fixtureToken)
        host.addChild(compose)
        compose.view.frame = host.view.bounds
        compose.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        host.view.addSubview(compose.view)
        compose.didMove(toParent: host)
        return host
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
