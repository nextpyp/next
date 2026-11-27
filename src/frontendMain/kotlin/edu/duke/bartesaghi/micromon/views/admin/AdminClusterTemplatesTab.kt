package edu.duke.bartesaghi.micromon.views.admin

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.PebbleCodeEditor
import edu.duke.bartesaghi.micromon.components.TabulatorProxy
import edu.duke.bartesaghi.micromon.components.forms.ArgInputClusterTemplate
import edu.duke.bartesaghi.micromon.services.ClusterTemplateEdit
import edu.duke.bartesaghi.micromon.services.Services
import edu.duke.bartesaghi.micromon.services.TemplateData
import io.kvision.core.Container
import io.kvision.form.text.text
import io.kvision.form.text.textArea
import io.kvision.html.*
import io.kvision.modal.Confirm
import io.kvision.modal.Modal
import io.kvision.tabulator.*
import kotlinx.browser.window


class AdminClusterTemplatesTab(val elem: Container) {

	private val proxy = TabulatorProxy<TemplateData>()

	private fun invalidateJobFormCache() {
		ArgInputClusterTemplate.clusterTemplates.clear()
	}

	private fun showTemplateForm(
		existing: ClusterTemplateEdit?,
		onSave: (ClusterTemplateEdit) -> Unit
	) {
		try {
			Modal(
				caption = if (existing == null) {
					"Add Cluster Template"
				} else {
					"Edit Cluster Template"
				},
				escape = true,
				closeButton = true,
				classes = setOf("admin-popup", "admin-cluster-template-popup", "max-height-dialog")
			).apply modal@{

				val pathText = text {
					label = "Filename"
					placeholder = "my-template.peb"
					value = existing?.path ?: ""
					disabled = existing != null
				}

				val titleText = text {
					label = "Title"
					value = existing?.title ?: ""
				}

				val descriptionText = text {
					label = "Description"
					value = existing?.description ?: ""
				}

				val commentText = textArea(rows = 3) {
					label = "Comment"
					value = existing?.comment ?: ""
				}

				val bodyEditor = PebbleCodeEditor(
					initialValue = existing?.body ?: DEFAULT_BODY,
					labelText = "Template body"
				)
				add(bodyEditor)

				p(
					"Pebble template for the SLURM sbatch script. See https://pebbletemplates.io/wiki/guide/basic-usage/",
					classes = setOf("admin-meta")
				)

				val saveButton = Button("Save").onClick save@{

					val path = pathText.value?.trim()
						?: return@save
					val title = titleText.value?.trim()
						?: return@save
					val body = bodyEditor.value

					if (path.isBlank() || title.isBlank() || body.isBlank()) {
						return@save
					}

					onSave(
						ClusterTemplateEdit(
							path = path,
							title = title,
							description = descriptionText.value?.trim()?.takeIf { it.isNotEmpty() },
							comment = commentText.value?.trim()?.takeIf { it.isNotEmpty() },
							body = body
						)
					)
					this@modal.hide()
				}
				addButton(saveButton)

				show()
				window.setTimeout({ bodyEditor.refreshEditor() }, 150)
			}
		} catch (t: Throwable) {
			t.alert()
		}
	}

	private fun add(edit: ClusterTemplateEdit) {
		AppScope.launch addLaunch@{

			val created = try {
				Services.admin.createClusterTemplate(edit)
			} catch (t: Throwable) {
				t.alert()
				return@addLaunch
			}

			invalidateJobFormCache()
			proxy.items = (proxy.items + created)
				.sortedBy { it.path }
		}
	}

	private fun edit(edit: ClusterTemplateEdit) {
		AppScope.launch editLaunch@{

			val updated = try {
				Services.admin.editClusterTemplate(edit)
			} catch (t: Throwable) {
				t.alert()
				return@editLaunch
			}

			invalidateJobFormCache()
			proxy.items = proxy.items
				.filter { it.path != updated.path }
				.toMutableList()
				.also { it.add(updated) }
				.sortedBy { it.path }
		}
	}

	private fun delete(template: TemplateData) {
		AppScope.launch deleteLaunch@{

			try {
				Services.admin.deleteClusterTemplate(template.path)
			} catch (t: Throwable) {
				t.alert()
				return@deleteLaunch
			}

			invalidateJobFormCache()
			proxy.items = proxy.items
				.filter { it.path != template.path }
		}
	}

	private fun openEdit(template: TemplateData) {
		AppScope.launch open@{

			val existing = try {
				Services.admin.getClusterTemplate(template.path)
			} catch (t: Throwable) {
				t.alert()
				return@open
			}

			try {
				showTemplateForm(existing) { edit(it) }
			} catch (t: Throwable) {
				t.alert()
			}
		}
	}

	private fun showDeleteForm(template: TemplateData) {
		Confirm.show(
			"Confirm Deletion",
			"Delete cluster template ${template.path}?"
		) {
			delete(template)
		}
	}

	init {

		proxy.tabulator = Tabulator.create(
			classes = setOf("table"),
			options = TabulatorOptions(
				layout = Layout.FITDATAFILL,
				columns = listOf(
					ColumnDefinition(
						"",
						cssClass = "blocks-table-actions-col",
						formatterComponentFunction = { _, _, key ->
							Div(classes = setOf("blocks-table-actions")).apply {

								val template = proxy.resolve(key)

								button("", icon = "far fa-edit").apply {
									title = "Edit this template"
								}.onClick {
									openEdit(template)
								}

								button("", icon = "fas fa-trash").apply {
									title = "Delete this template"
									if (template.path == DEFAULT_PATH) {
										disabled = true
										title = "Cannot delete the default template"
									}
								}.onClick {
									showDeleteForm(template)
								}
							}
						},
						headerSort = false,
						minWidth = 100
					),
					ColumnDefinition(
						"Filename",
						formatterComponentFunction = { _, _, key ->
							Span(proxy.resolve(key).path)
						},
						sorterFunction = proxy.sorter { it.path.lowercase() }
					),
					ColumnDefinition(
						"Title",
						formatterComponentFunction = { _, _, key ->
							Span(proxy.resolve(key).title)
						},
						sorterFunction = proxy.sorter { it.title.lowercase() }
					),
					ColumnDefinition(
						"Description",
						formatterComponentFunction = { _, _, key ->
							Span(proxy.resolve(key).description ?: "")
						},
						headerSort = false
					)
				),
				pagination = PaginationMode.LOCAL,
				paginationSize = 10
			),
		)

		val showAddButton = Button("Add Template", icon = "fas fa-plus").onClick {
			showTemplateForm(null) { add(it) }
		}

		// layout elements: the same sheet, toolbar, and table as the Users tab
		elem.addCssClass("tab")
		elem.div(classes = setOf("admin-sheet")) {
			p(
				"SLURM sbatch templates stored under the configured templates directory.",
				classes = setOf("admin-meta")
			)
			div(classes = setOf("filter-table", "admin-list-table")) {
				div(classes = setOf("selection", "admin-list-toolbar")) {
					div(classes = setOf("admin-list-add")) {
						add(showAddButton)
					}
				}
				add(this@AdminClusterTemplatesTab.proxy.tabulatorOrThrow)
			}
		}

		AppScope.launch {

			val loadingElem = elem.loading("Fetching cluster templates ...")
			try {
				delayAtLeast(200) {
					proxy.items = Services.admin.getClusterTemplates()
						.sortedBy { it.path }
				}
			} catch (t: Throwable) {
				elem.errorMessage(t)
				return@launch
			} finally {
				elem.remove(loadingElem)
			}
		}
	}

	companion object {

		private const val DEFAULT_PATH = "default.peb"

		private val DEFAULT_BODY = """
			|#!/bin/bash
			|
			|#SBATCH --job-name={{ job.name }}
			|
			|{% if job.dependency | exists %}
			|#SBATCH --dependency={{ job.dependency }}
			|{% endif %}
			|
			|{% if job.array | exists %}
			|#SBATCH --array={{ job.array }}
			|{% endif %}
			|
			|{% if job.nodes | exists %}
			|#SBATCH --nodes={{ job.nodes }}
			|{% endif %}
			|
			|{% if job.ntasks | exists %}
			|#SBATCH --ntasks={{ job.ntasks }}
			|{% endif %}
			|
			|{% if job['ntasks-per-node'] | exists %}
			|#SBATCH --ntasks-per-node={{ job['ntasks-per-node'] }}
			|{% endif %}
			|
			|{% if job['cpus-per-task'] | exists %}
			|#SBATCH --cpus-per-task={{ job['cpus-per-task'] }}
			|{% endif %}
			|
			|{% if job.mem | exists %}
			|#SBATCH --mem={{ job.mem }}
			|{% endif %}
			|
			|{% if job.time | exists %}
			|#SBATCH --time={{ job.time }}
			|{% endif %}
			|
			|{{ job.commands | raw }}
		""".trimMargin()
	}
}
