@file:Suppress("FunctionNaming", "ktlint:standard:function-naming")

package com.clibeats.presentation.settings

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.clibeats.R

@Composable
internal fun DownloadDestination(
    folder: String?,
    choose: (Uri?) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    var denied by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                denied = runCatching { resolver.takePersistableUriPermission(tree, flags) }.isFailure
                if (!denied) choose(tree)
            }
        }
    val label = folder?.let { DocumentsContract.getTreeDocumentId(Uri.parse(it)) }
    Text(stringResource(R.string.destination, label ?: stringResource(R.string.internal_storage)))
    Text(stringResource(if (denied) R.string.folder_denied else R.string.folder_explain))
    TextButton(onClick = { picker.launch(folder?.let(Uri::parse)) }) { Text(stringResource(R.string.choose_folder)) }
    if (folder != null) {
        TextButton(onClick = { choose(null) }) { Text(stringResource(R.string.internal_storage)) }
    }
}
