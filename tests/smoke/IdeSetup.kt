package sandbox

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.PathManager
import java.nio.file.Path

// Android Studio prompts for optional Google sign-in on a fresh profile. Do not ask or sign in during UI tests.
internal fun prepareSyntheticProfile(report: Path) {
    check(Path.of(PathManager.getConfigPath()) == report.parent.resolve("config"))
    val app = ApplicationInfo.getInstance()
    if (app.build.productCode == "AI") {
        PropertiesComponent.getInstance().setValue("com.google.gct.login2.ui.StartupSignInDialog.shownVersion",
            "${app.majorVersion}.${app.minorVersion}")
    }
}
