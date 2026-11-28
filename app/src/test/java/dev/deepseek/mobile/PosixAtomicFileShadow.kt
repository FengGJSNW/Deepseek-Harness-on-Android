package dev.deepseek.mobile

import android.util.AtomicFile
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Keep Android's replace-by-rename contract on Windows without mocking persistence or reads. */
@Implements(AtomicFile::class)
class PosixAtomicFileShadow {
    companion object {
        @JvmStatic
        @Implementation(minSdk = 30)
        fun rename(source: File, target: File) {
            if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
                Shadow.directlyOn<Any?, AtomicFile>(
                    AtomicFile::class.java,
                    "rename",
                    ClassParameter.from(File::class.java, source),
                    ClassParameter.from(File::class.java, target),
                )
                return
            }
            // AOSP deletes an empty directory target before rename. Keep that restriction.
            if (target.isDirectory) Files.delete(target.toPath())
            // No copy/delete or non-atomic fallback: an unsupported host must fail the test.
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }
}
