package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.views.*
import io.kvision.Application
import io.kvision.core.Component
import io.kvision.panel.ContainerType
import io.kvision.panel.Root
import io.kvision.require
import io.kvision.startApplication
import io.kvision.toast.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch


class App : Application() {

	companion object {

		/**
		 * A list of all the views for the JavaScript router.
		 * NOTE: Every view should have its entry here, or refreshing a page showing that view will fail with weird errors
		 */
		val VIEWS: List<Routed> =
			// NOTE: keeping this list in alphabetical order makes comaparing to the source files easier
			listOf(
				AdminView.Companion,
				AppsView.Companion,
				BlockView.Companion,
				DashboardView.Companion,
				IntegratedRefinementView.Companion,
				SingleParticleClass2dView.Companion,
				SingleParticleRelionExtractView.Companion,
				SingleParticleClassSelectionView.Companion,
				SingleParticleClass3dSelectionView.Companion,
				LoginView.Companion,
				ProjectView.Companion,
				SessionsView.Companion,
				SetPasswordView.Companion,
				SingleParticleImportDataView.Companion,
				SingleParticleRawDataView.Companion,
				SingleParticleRelionDataView.Companion,
				SingleParticlePreprocessingView.Companion,
				SingleParticlePurePreprocessingView.Companion,
				SingleParticleDenoisingView.Companion,
				SingleParticleDenoisingTrainingView.Companion,
				SingleParticleDenoisingEvalView.Companion,
				SingleParticleSegmentationView.Companion,
				SingleParticlePrismPypView.Companion,
				SingleParticlePickingView.Companion,
				SingleParticleParticlesTrainView.Companion,
				SingleParticleParticlesEvalView.Companion,
				SingleParticleMergeDataView.Companion,
				SingleParticleMergeParticlesView.Companion,
				SingleParticleDrgnView.Companion,
				SingleParticleSessionDataView.Companion,
				SingleParticleSessionView.Companion,
				Tomography3DAVGView.Companion,
				TomographySvaCenterView.Companion,
				TomographySvaClassifyView.Companion,
				TomographySvaRefineView.Companion,
				TomographySvaMraView.Companion,
				TomographyClassSelectionView.Companion,
				TomographyClass3dSelectionView.Companion,
				TomographyDenoisingEvalView.Companion,
				TomographyDenoisingTrainingView.Companion,
				TomographyMissAlignInferView.Companion,
				TomographyMissAlignTrainView.Companion,
				TomographyImportDataView.Companion,
				TomographyImportDataPureView.Companion,
				TomographyRawDataView.Companion,
				TomographyRelionDataView.Companion,
				TomographyMergeDataView.Companion,
				TomographyMergeParticlesView.Companion,
				TomographyFulltiltEvalView.Companion,
				TomographyEasymodeEvalView.Companion,
				TomographyMiloEvalView.Companion,
				TomographyMiloTrainView.Companion,
				TomographyParticlesEvalView.Companion,
				TomographyParticlesTrainView.Companion,
				TomographyPickingClosedView.Companion,
				TomographyPickingOpenView.Companion,
				TomographyPickingView.Companion,
				TomographyPreprocessingView.Companion,
				TomographyPurePreprocessingView.Companion,
				TomographyWarpPreprocessingView.Companion,
				TomographySegmentationClosedView.Companion,
				TomographySegmentationOpenView.Companion,
				TomographySessionDataView.Companion,
				TomographySessionView.Companion,
				TomographyStackExtractView.Companion,
				TomographySubvolExtractView.Companion,
				TomographyDrgnTrainView.Companion,
				TomographyDrgnEvalView.Companion,
				TomographyDrgnEvalVolsView.Companion,
				YourAccountView.Companion
			)

		/**
		 * Make sure the view is registered, by throwing an error if it's not.
		 */
		fun checkView(view: View) {

			if (view.routed == null) {
				// not a routed view, no need to register with the App
				return
			}

			if (VIEWS.none { it === view.routed }) {
				throw Error("View not registered with app: ${view::class.simpleName}")
			}
		}
	}

	override fun start(state: Map<String,Any>) {

		// measures how busy the page is, when asked to
		PerfProbe.start()

		// a sign-in page in place of a reply to the server shows one message to reload, not an error per call
		SignInExpiry.install()

		// get the root element from the HTML
		// I AM ROOT!
        val root = Root("mmapp", ContainerType.FIXED)

		// load our CSS here, after CSS from KVision loads, so we can override
		require("css/micromon.css")

		// also load assets from npm libraries
		require("nouislider/distribute/nouislider.css")
		require("photoswipe/dist/photoswipe.css")
		require("photoswipe/dist/default-skin/default-skin.css")
		require("codemirror/lib/codemirror.css")
		require("codemirror/theme/idea.css")

		// build the viewport
		val viewport = Viewport(root)
		root.add(viewport)

		// set the default route to redirect to a default view
		routing.register {
			DashboardView.go()
		}

		// register views with the js router
		routing.register(VIEWS, viewport)
    }
}

val app = App()

class CoroutineScopeWrapper {

	// NOTE: a supervisor job keeps one task's unhandled exception from cancelling every other task.
	//       With a regular job, a single failure anywhere cancelled the whole scope,
	//       which silently ended every open websocket connection on the page.
	private val scope = CoroutineScope(SupervisorJob() + window.asCoroutineDispatcher())

	private val exceptionHandler = CoroutineExceptionHandler { _, t ->

		t.reportError()

		// once the sign-in has expired, the message to reload says what's wrong
		if (SignInExpiry.expired) {
			return@CoroutineExceptionHandler
		}

		// show the user something
		Toast.error("The operation caused an unhandled error: ${t.message ?: "(unknown)"}")
	}

	fun launch(block: suspend CoroutineScope.() -> Unit) =
		scope.launch(exceptionHandler, block = block)

}

val AppScope = CoroutineScopeWrapper()

fun main() {
    startApplication(::App)
}

/**
 * Efficiently make multiple updates to the DOM at once.
 * KVision's use of Snabbdom is pretty inefficient, so we need to give it some hints to work fast.
 */
fun Component.batch(block: () -> Unit) =
	singleRender(block)
