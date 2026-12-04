package com.example.pocketscan.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.feature.autocollect.AutoImportScreen
import com.example.pocketscan.feature.capture.CaptureScreen
import com.example.pocketscan.feature.document.DocumentScreen
import com.example.pocketscan.feature.editor.EditorScreen
import com.example.pocketscan.feature.home.HomeScreen

object Routes {
    const val HOME = "home"
    const val AUTO_IMPORT = "auto_import"
    const val CAPTURE = "capture?documentId={documentId}"
    const val DOCUMENT = "document/{documentId}"
    const val EDITOR = "editor/{documentId}/{pageId}"
    const val RETAAKE = "retake/{documentId}/{pageId}"

    fun capture(documentId: Long = -1L) = "capture?documentId=$documentId"
    fun document(documentId: Long) = "document/$documentId"
    fun editor(documentId: Long, pageId: Long) = "editor/$documentId/$pageId"
    fun retake(documentId: Long, pageId: Long) = "retake/$documentId/$pageId"
}

@Composable
fun AppNavHost(repository: DocumentRepository) {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = Routes.HOME
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                repository = repository,
                onOpenDocument = { documentId ->
                    navController.navigate(Routes.document(documentId))
                },
                onNewScan = {
                    navController.navigate(Routes.capture())
                },
                onAutoImport = {
                    navController.navigate(Routes.AUTO_IMPORT)
                }
            )
        }

        composable(Routes.AUTO_IMPORT) {
            AutoImportScreen(
                repository = repository,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Routes.CAPTURE,
            arguments = listOf(
                navArgument("documentId") {
                    type = NavType.LongType
                    defaultValue = -1L
                }
            )
        ) { entry ->
            val documentId = entry.arguments?.getLong("documentId") ?: -1L
            CaptureScreen(
                repository = repository,
                documentId = documentId,
                onCaptured = { savedDocumentId, pageId ->
                    navController.navigate(Routes.editor(savedDocumentId, pageId)) {
                        popUpTo(Routes.HOME)
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Routes.DOCUMENT,
            arguments = listOf(navArgument("documentId") { type = NavType.LongType })
        ) { entry ->
            val documentId = entry.arguments?.getLong("documentId") ?: return@composable
            DocumentScreen(
                repository = repository,
                documentId = documentId,
                onBack = { navController.popBackStack() },
                onOpenPage = { pageId ->
                    navController.navigate(Routes.editor(documentId, pageId))
                },
                onAddPage = {
                    navController.navigate(Routes.capture(documentId))
                },
                onRetakePage = { pageId ->
                    navController.navigate(Routes.retake(documentId, pageId))
                }
            )
        }

        composable(
            route = Routes.RETAAKE,
            arguments = listOf(
                navArgument("documentId") { type = NavType.LongType },
                navArgument("pageId") { type = NavType.LongType }
            )
        ) { entry ->
            val documentId = entry.arguments?.getLong("documentId") ?: return@composable
            val pageId = entry.arguments?.getLong("pageId") ?: return@composable
            CaptureScreen(
                repository = repository,
                documentId = documentId,
                onCaptured = { _, _ -> },
                onBack = { navController.popBackStack() },
                retakePageId = pageId,
                onRetaken = { navController.popBackStack() }
            )
        }

        composable(
            route = Routes.EDITOR,
            arguments = listOf(
                navArgument("documentId") { type = NavType.LongType },
                navArgument("pageId") { type = NavType.LongType }
            )
        ) { entry ->
            val documentId = entry.arguments?.getLong("documentId") ?: return@composable
            val pageId = entry.arguments?.getLong("pageId") ?: return@composable
            EditorScreen(
                repository = repository,
                documentId = documentId,
                pageId = pageId,
                onBack = { navController.popBackStack() },
                onDone = {
                    navController.popBackStack(Routes.HOME, false)
                }
            )
        }
    }
}
