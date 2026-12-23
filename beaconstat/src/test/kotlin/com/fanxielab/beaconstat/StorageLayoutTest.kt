package com.fanxielab.beaconstat

import android.content.Context
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class StorageLayoutTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun identityIsUnderFilesDir() {
        assertThat(StoragePaths.identity(context))
            .isEqualTo(context.filesDir.resolve("beaconstat/identity.json"))
    }

    @Test fun queueIsUnderNoBackupFilesDir() {
        assertThat(StoragePaths.queue(context))
            .isEqualTo(context.noBackupFilesDir.resolve("beaconstat/queue.json"))
    }

    @Test fun tokenIsUnderNoBackupFilesDir() {
        assertThat(StoragePaths.token(context))
            .isEqualTo(context.noBackupFilesDir.resolve("beaconstat/token"))
    }

    @Test fun identityIsBackedUpButQueueAndTokenAreNot() {
        assertThat(context.filesDir).isNotEqualTo(context.noBackupFilesDir)
        assertThat(StoragePaths.identity(context).path).startsWith(context.filesDir.path)
        assertThat(StoragePaths.identity(context).path).doesNotContain(context.noBackupFilesDir.path)
        assertThat(StoragePaths.queue(context).path).startsWith(context.noBackupFilesDir.path)
        assertThat(StoragePaths.token(context).path).startsWith(context.noBackupFilesDir.path)
    }
}
