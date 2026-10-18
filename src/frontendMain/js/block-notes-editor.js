/**
 * TipTap notebook for a block's notes.
 * Loaded through the webpack alias "block-notes-editor".
 */
function unwrap(mod) {
	if (mod && mod.__esModule && mod.default) {
		return mod.default;
	}
	if (mod && mod.default && !mod.Editor && !mod.configure && !mod.create) {
		return mod.default;
	}
	return mod;
}

function pick(mod, name) {
	if (mod && typeof mod[name] !== "undefined") {
		return mod[name];
	}
	if (mod && mod.default && typeof mod.default[name] !== "undefined") {
		return mod.default[name];
	}
	return unwrap(mod);
}

function buildLowlight(CodeBlockLowlight) {
	var lowlightMod = require("lowlight");
	var lowlight = lowlightMod.lowlight
		|| (lowlightMod.default && lowlightMod.default.lowlight)
		|| unwrap(lowlightMod);
	return CodeBlockLowlight.configure({ lowlight: lowlight });
}

function createBlockNotesEditor(host, options) {
	var core = require("@tiptap/core");
	var Editor = pick(core, "Editor");
	var Node = pick(core, "Node");
	var mergeAttributes = pick(core, "mergeAttributes");
	var StarterKit = unwrap(require("@tiptap/starter-kit"));
	var Link = unwrap(require("@tiptap/extension-link"));
	var Image = unwrap(require("@tiptap/extension-image"));
	var Table = unwrap(require("@tiptap/extension-table"));
	var TableRow = unwrap(require("@tiptap/extension-table-row"));
	var TableCell = unwrap(require("@tiptap/extension-table-cell"));
	var TableHeader = unwrap(require("@tiptap/extension-table-header"));
	var TaskList = unwrap(require("@tiptap/extension-task-list"));
	var TaskItem = unwrap(require("@tiptap/extension-task-item"));
	var Placeholder = unwrap(require("@tiptap/extension-placeholder"));
	var TextAlign = unwrap(require("@tiptap/extension-text-align"));
	var Highlight = unwrap(require("@tiptap/extension-highlight"));
	var Underline = unwrap(require("@tiptap/extension-underline"));
	var Extension = pick(core, "Extension");
	var Markdown = pick(require("tiptap-markdown"), "Markdown");

	var codeBlock = null;
	try {
		codeBlock = buildLowlight(unwrap(require("@tiptap/extension-code-block-lowlight")));
	} catch (err) {
		console.warn("Block notes: syntax highlighting unavailable", err);
	}

	var Callout = Node.create({
		name: "callout",
		group: "block",
		content: "block+",
		defining: true,
		addAttributes: function () {
			return {
				kind: { default: "decision" }
			};
		},
		parseHTML: function () {
			return [{
				tag: "aside[data-callout]",
				getAttrs: function (element) {
					return { kind: element.getAttribute("data-callout") || "decision" };
				}
			}];
		},
		renderHTML: function (props) {
			var kind = (props.HTMLAttributes && props.HTMLAttributes.kind) || "decision";
			return ["aside", mergeAttributes(props.HTMLAttributes, {
				"data-callout": kind,
				class: "notes-callout notes-callout-" + kind
			}), 0];
		},
		addCommands: function () {
			return {
				setCallout: function (kind) {
					return function (commandProps) {
						return commandProps.commands.insertContent({
							type: "callout",
							attrs: { kind: kind },
							content: [{ type: "paragraph" }]
						});
					};
				}
			};
		},
		addStorage: function () {
			return {
				markdown: {
					serialize: function (state, node) {
						var kind = node.attrs.kind || "decision";
						state.write('<aside data-callout="' + kind + '">\n\n');
						state.renderContent(node);
						state.write("</aside>\n\n");
					},
					parse: {}
				}
			};
		}
	});

	var kitOptions = {};
	if (codeBlock) {
		kitOptions.codeBlock = false;
	}

	var imageBase = options.imageBase || "";

	function rewriteIn(markdown) {
		if (!markdown) {
			return "";
		}
		return String(markdown)
			.split("](notes-images/").join("](" + imageBase)
			.split('src="notes-images/').join('src="' + imageBase);
	}

	function rewriteOut(markdown) {
		if (!markdown || !imageBase) {
			return markdown || "";
		}
		return String(markdown).split(imageBase).join("notes-images/");
	}

	function markdownStorage(editor) {
		return editor.storage && editor.storage.markdown;
	}

	function readMarkdown(editor) {
		var storage = markdownStorage(editor);
		var text = "";
		if (storage && typeof storage.getMarkdown === "function") {
			text = storage.getMarkdown();
		} else {
			text = editor.getHTML();
		}
		return rewriteOut(text);
	}

	var slash = document.createElement("div");
	slash.className = "block-notes-slash";
	slash.style.display = "none";
	document.body.appendChild(slash);

	var bubble = document.createElement("div");
	bubble.className = "block-notes-bubble";
	bubble.style.display = "none";
	document.body.appendChild(bubble);

	var linkPop = document.createElement("div");
	linkPop.className = "block-notes-link";
	linkPop.hidden = true;
	document.body.appendChild(linkPop);
	var linkFrom = 0;
	var linkTo = 0;

	var slashItems = [];
	var slashIndex = 0;
	var slashOpen = false;

	function hideSlash() {
		slashOpen = false;
		slash.style.display = "none";
		slash.innerHTML = "";
	}

	function hideBubble() {
		bubble.style.display = "none";
	}

	var editor = new Editor({
		element: host,
		editable: options.editable !== false,
		extensions: [
			StarterKit.configure(kitOptions),
			codeBlock,
			Link.configure({ openOnClick: options.editable === false, autolink: true }),
			Image.configure({ inline: false, allowBase64: false }),
			Table.configure({ resizable: false }),
			TableRow,
			TableHeader,
			TableCell,
			TaskList,
			TaskItem.configure({ nested: true }),
			TextAlign.configure({ types: ["heading", "paragraph"] }),
			Highlight.configure({ multicolor: true }),
			Underline,
			blockSpacing(Extension),
			Placeholder.configure({ placeholder: "Write a note, or type / for blocks" }),
			Callout,
			Markdown.configure({ html: true, transformPastedText: true, transformCopiedText: true })
		].filter(Boolean),
		content: rewriteIn(options.markdown || ""),
		editorProps: {
			attributes: { class: "block-notes-prose" },
			handlePaste: function (_view, event) {
				return takeImageFiles(event.clipboardData && event.clipboardData.files, event);
			},
			handleDrop: function (_view, event) {
				return takeImageFiles(event.dataTransfer && event.dataTransfer.files, event);
			},
			handleKeyDown: function (_view, event) {
				if (!slashOpen) {
					return false;
				}
				if (event.key === "ArrowDown") {
					event.preventDefault();
					moveSlash(1);
					return true;
				}
				if (event.key === "ArrowUp") {
					event.preventDefault();
					moveSlash(-1);
					return true;
				}
				if (event.key === "Enter") {
					event.preventDefault();
					chooseSlash(slashIndex);
					return true;
				}
				if (event.key === "Escape") {
					event.preventDefault();
					hideSlash();
					return true;
				}
				return false;
			}
		},
		onUpdate: function () {
			refreshSlash();
			if (format) {
				format.refresh();
			}
			if (typeof options.onChange === "function") {
				options.onChange();
			}
		},
		onSelectionUpdate: function () {
			refreshSlash();
			refreshBubble();
			if (format) {
				format.refresh();
			}
		},
		onBlur: function () {
			window.setTimeout(hideBubble, 120);
		}
	});

	function commands() {
		return [
			item("Heading 1", "Large heading", "h1 heading", function () {
				editor.chain().focus().setHeading({ level: 1 }).run();
			}),
			item("Heading 2", "Section heading", "h2 heading", function () {
				editor.chain().focus().setHeading({ level: 2 }).run();
			}),
			item("Heading 3", "Small heading", "h3 heading", function () {
				editor.chain().focus().setHeading({ level: 3 }).run();
			}),
			item("Bullet list", "Unordered list", "bullet ul list", function () {
				editor.chain().focus().toggleBulletList().run();
			}),
			item("Numbered list", "Ordered list", "numbered ol list", function () {
				editor.chain().focus().toggleOrderedList().run();
			}),
			item("Task list", "Checklist", "todo task check", function () {
				editor.chain().focus().toggleTaskList().run();
			}),
			item("Quote", "Quoted text", "quote blockquote", function () {
				editor.chain().focus().toggleBlockquote().run();
			}),
			item("Code block", "Command or parameters", "code fence", function () {
				editor.chain().focus().toggleCodeBlock().run();
			}),
			item("Table", "3 by 3 table", "table grid", function () {
				editor.chain().focus().insertTable({ rows: 3, cols: 3, withHeaderRow: true }).run();
			}),
			item("Decision", "What was kept or rejected", "decision callout", function () {
				editor.chain().focus().setCallout("decision").run();
			}),
			item("Problem", "What failed", "problem warning callout", function () {
				editor.chain().focus().setCallout("problem").run();
			}),
			item("Next step", "What to do next", "next handoff callout", function () {
				editor.chain().focus().setCallout("next").run();
			}),
			item("Divider", "Horizontal line", "hr divider rule", function () {
				editor.chain().focus().setHorizontalRule().run();
			})
		];
	}

	function item(title, hint, keywords, run) {
		return { title: title, hint: hint, keywords: (title + " " + keywords).toLowerCase(), run: run };
	}

	function slashQuery() {
		var selection = editor.state.selection;
		if (!selection.empty) {
			return null;
		}
		var parent = selection.$from.parent;
		if (!parent || parent.type.name !== "paragraph") {
			return null;
		}
		var text = parent.textBetween(0, selection.$from.parentOffset, "\n", "\ufffc");
		var match = /^\/([a-z0-9 ]*)$/i.exec(text);
		if (!match) {
			return null;
		}
		return match[1].toLowerCase();
	}

	function refreshSlash() {
		var query = slashQuery();
		if (query === null || options.editable === false) {
			hideSlash();
			return;
		}
		var all = commands();
		slashItems = all.filter(function (entry) {
			return query.length === 0 || entry.keywords.indexOf(query) !== -1;
		}).slice(0, 8);
		if (slashItems.length === 0) {
			hideSlash();
			return;
		}
		if (slashIndex >= slashItems.length) {
			slashIndex = 0;
		}
		slashOpen = true;
		slash.innerHTML = "";
		slashItems.forEach(function (entry, index) {
			var row = document.createElement("button");
			row.type = "button";
			row.className = "block-notes-slash-item" + (index === slashIndex ? " active" : "");
			var label = document.createElement("span");
			label.className = "block-notes-slash-title";
			label.textContent = entry.title;
			var hint = document.createElement("span");
			hint.className = "block-notes-slash-hint";
			hint.textContent = entry.hint;
			row.appendChild(label);
			row.appendChild(hint);
			row.addEventListener("mousedown", function (event) {
				event.preventDefault();
				chooseSlash(index);
			});
			slash.appendChild(row);
		});
		var coords = editor.view.coordsAtPos(editor.state.selection.from);
		slash.style.display = "block";
		slash.style.left = Math.max(8, coords.left) + "px";
		slash.style.top = (coords.bottom + 6) + "px";
	}

	function moveSlash(delta) {
		if (!slashItems.length) {
			return;
		}
		slashIndex = (slashIndex + delta + slashItems.length) % slashItems.length;
		refreshSlash();
	}

	function chooseSlash(index) {
		var entry = slashItems[index];
		if (!entry) {
			return;
		}
		var from = editor.state.selection.from;
		var parentOffset = editor.state.selection.$from.parentOffset;
		editor.chain().focus().deleteRange({ from: from - parentOffset, to: from }).run();
		hideSlash();
		entry.run();
	}

	function bubbleButton(icon, title, active, run) {
		var button = document.createElement("button");
		button.type = "button";
		button.className = "block-notes-bubble-btn" + (active ? " active" : "");
		button.title = title;
		button.innerHTML = '<i class="' + icon + '"></i>';
		button.addEventListener("mousedown", function (event) {
			event.preventDefault();
		});
		button.addEventListener("click", function (event) {
			event.preventDefault();
			run();
			refreshBubble();
		});
		return button;
	}

	function refreshBubble() {
		var selection = editor.state.selection;
		if (!editor.isEditable || !selection || selection.empty) {
			hideBubble();
			return;
		}
		var dom = window.getSelection();
		if (!dom || dom.rangeCount === 0) {
			hideBubble();
			return;
		}
		var rect = dom.getRangeAt(0).getBoundingClientRect();
		if (!rect || rect.width === 0) {
			hideBubble();
			return;
		}
		bubble.innerHTML = "";
		bubble.appendChild(bubbleButton("fas fa-bold", "Bold", editor.isActive("bold"), function () {
			editor.chain().focus().toggleBold().run();
		}));
		bubble.appendChild(bubbleButton("fas fa-italic", "Italic", editor.isActive("italic"), function () {
			editor.chain().focus().toggleItalic().run();
		}));
		bubble.appendChild(bubbleButton("fas fa-strikethrough", "Strike", editor.isActive("strike"), function () {
			editor.chain().focus().toggleStrike().run();
		}));
		bubble.appendChild(bubbleButton("fas fa-underline", "Underline", editor.isActive("underline"), function () {
			editor.chain().focus().toggleUnderline().run();
		}));
		bubble.appendChild(bubbleButton("fas fa-code", "Code", editor.isActive("code"), function () {
			editor.chain().focus().toggleCode().run();
		}));
		bubble.appendChild(bubbleButton("fas fa-link", "Link", editor.isActive("link"), function () {
			openLinkPop();
		}));
		bubble.style.display = "flex";
		bubble.style.left = Math.max(8, rect.left) + "px";
		bubble.style.top = Math.max(8, rect.top - 42) + "px";
	}

	function takeImageFiles(fileList, event) {
		if (!fileList || !fileList.length || typeof options.uploadImage !== "function") {
			return false;
		}
		var file = null;
		for (var i = 0; i < fileList.length; i++) {
			if (fileList[i].type && fileList[i].type.indexOf("image/") === 0) {
				file = fileList[i];
				break;
			}
		}
		if (!file) {
			return false;
		}
		event.preventDefault();
		readImage(file).then(function (payload) {
			return options.uploadImage(payload.filename, payload.base64, payload.mediaType);
		}).then(function (url) {
			if (url) {
				editor.chain().focus().setImage({ src: url, alt: "image" }).run();
			}
		}).catch(function (err) {
			console.error("Block notes: image upload failed", err);
		});
		return true;
	}

	function readImage(file) {
		return new Promise(function (resolve, reject) {
			var reader = new FileReader();
			reader.onload = function () {
				var result = String(reader.result || "");
				var comma = result.indexOf(",");
				resolve({
					filename: file.name || "image.png",
					mediaType: file.type || "image/png",
					base64: comma >= 0 ? result.slice(comma + 1) : result
				});
			};
			reader.onerror = function () {
				reject(reader.error || new Error("Could not read the image"));
			};
			reader.readAsDataURL(file);
		});
	}

	keepFormattingInMarkdown(editor);
	var format = mountFormatBar(editor, host, options, readImage);

	document.addEventListener("mousedown", onDocumentMouseDown);

	function openLinkPop() {
		hideBubble();
		var selection = editor.state.selection;
		linkFrom = selection.from;
		linkTo = selection.to;
		var previous = (editor.getAttributes("link") || {}).href || "";
		linkPop.innerHTML = "";
		var label = document.createElement("div");
		label.className = "block-notes-link-label";
		label.textContent = previous ? "Edit link" : "Add link";
		var input = document.createElement("input");
		input.type = "url";
		input.className = "block-notes-link-input";
		input.placeholder = "https://";
		input.value = previous;
		input.setAttribute("aria-label", "Link URL");
		var actions = document.createElement("div");
		actions.className = "block-notes-link-actions";
		actions.appendChild(linkAction(previous ? "Update" : "Add link", true, function () {
			applyLink(input.value);
		}));
		if (previous) {
			actions.appendChild(linkAction("Remove", false, function () {
				editor.chain().focus().setTextSelection({ from: linkFrom, to: linkTo }).extendMarkRange("link").unsetLink().run();
				closeLinkPop();
			}));
		}
		actions.appendChild(linkAction("Cancel", false, function () {
			closeLinkPop();
			editor.commands.focus();
		}));
		linkPop.appendChild(label);
		linkPop.appendChild(input);
		linkPop.appendChild(actions);
		var coords = editor.view.coordsAtPos(selection.from);
		linkPop.hidden = false;
		linkPop.style.left = Math.max(8, coords.left) + "px";
		linkPop.style.top = (coords.bottom + 8) + "px";
		input.focus();
		input.select();
		input.addEventListener("keydown", function (event) {
			if (event.key === "Enter") {
				event.preventDefault();
				applyLink(input.value);
			} else if (event.key === "Escape") {
				event.preventDefault();
				closeLinkPop();
				editor.commands.focus();
			}
		});
	}

	function applyLink(url) {
		var href = String(url || "").trim();
		var chain = editor.chain().focus().setTextSelection({ from: linkFrom, to: linkTo });
		if (!href) {
			chain.extendMarkRange("link").unsetLink().run();
		} else {
			chain.extendMarkRange("link").setLink({ href: href }).run();
		}
		closeLinkPop();
	}

	function closeLinkPop() {
		linkPop.hidden = true;
		linkPop.innerHTML = "";
	}

	function linkAction(text, primary, run) {
		var button = document.createElement("button");
		button.type = "button";
		button.className = "block-notes-link-btn" + (primary ? " is-primary" : "");
		button.textContent = text;
		button.addEventListener("mousedown", function (event) {
			event.preventDefault();
		});
		button.addEventListener("click", function (event) {
			event.preventDefault();
			run();
		});
		return button;
	}

	function onDocumentMouseDown(event) {
		if (!slash.contains(event.target)) {
			hideSlash();
		}
		if (!linkPop.hidden && !linkPop.contains(event.target)) {
			closeLinkPop();
		}
	}

	return {
		getMarkdown: function () {
			return readMarkdown(editor);
		},
		setMarkdown: function (markdown) {
			editor.commands.setContent(rewriteIn(markdown || ""), false);
		},
		getHTML: function () {
			return editor.getHTML();
		},
		insertMarkdown: function (markdown) {
			var storage = markdownStorage(editor);
			var body = rewriteIn(markdown || "");
			var html = storage && storage.parser ? storage.parser.parse(body) : body;
			editor.chain().focus().insertContent(html).run();
		},
		undo: function () {
			editor.chain().focus().undo().run();
		},
		redo: function () {
			editor.chain().focus().redo().run();
		},
		focus: function () {
			editor.commands.focus();
		},
		destroy: function () {
			document.removeEventListener("mousedown", onDocumentMouseDown);
			hideSlash();
			hideBubble();
			closeLinkPop();
			slash.remove();
			bubble.remove();
			linkPop.remove();
			if (format) {
				format.destroy();
			}
			editor.destroy();
		},
		setEditable: function (value) {
			editor.setEditable(!!value);
			if (format) {
				format.setEditable(!!value);
			}
			if (!value) {
				hideBubble();
				hideSlash();
				closeLinkPop();
			}
		},
		isEmpty: function () {
			return editor.isEmpty;
		}
	};
}

function blockSpacing(Extension) {
	return Extension.create({
		name: "blockSpacing",
		addGlobalAttributes: function () {
			return [{
				types: ["paragraph", "heading"],
				attributes: {
					spacing: {
						default: null,
						parseHTML: function (element) {
							return element.getAttribute("data-spacing");
						},
						renderHTML: function (attributes) {
							if (!attributes.spacing) {
								return {};
							}
							return { "data-spacing": attributes.spacing };
						}
					}
				}
			}];
		}
	});
}

function keepFormattingInMarkdown(editor) {
	var paragraph = findExtension(editor, "paragraph");
	var heading = findExtension(editor, "heading");
	var highlight = findExtension(editor, "highlight");
	var underline = findExtension(editor, "underline");
	if (paragraph && paragraph.storage && paragraph.storage.markdown) {
		var paragraphBase = paragraph.storage.markdown.serialize;
		paragraph.storage.markdown.serialize = function (state, node) {
			if (blockNeedsHtml(node)) {
				writeHtmlBlock(state, node, "p");
				return;
			}
			paragraphBase(state, node);
		};
	}
	if (heading && heading.storage && heading.storage.markdown) {
		var headingBase = heading.storage.markdown.serialize;
		heading.storage.markdown.serialize = function (state, node) {
			if (blockNeedsHtml(node)) {
				var level = node.attrs.level || 1;
				writeHtmlBlock(state, node, "h" + level);
				return;
			}
			headingBase(state, node);
		};
	}
	if (highlight) {
		highlight.storage = highlight.storage || {};
		highlight.storage.markdown = {
			serialize: {
				open: function (_state, mark) {
					var color = safeColor(mark.attrs && mark.attrs.color);
					if (!color) {
						return "<mark>";
					}
					return '<mark data-color="' + color + '" style="background-color:' + color + '">';
				},
				close: "</mark>",
				expelEnclosingWhitespace: true
			},
			parse: {}
		};
	}
	if (underline) {
		underline.storage = underline.storage || {};
		underline.storage.markdown = {
			serialize: { open: "<u>", close: "</u>", expelEnclosingWhitespace: true },
			parse: {}
		};
	}
}

function findExtension(editor, name) {
	var list = editor.extensionManager && editor.extensionManager.extensions;
	if (!list) {
		return null;
	}
	for (var i = 0; i < list.length; i++) {
		if (list[i].name === name) {
			return list[i];
		}
	}
	return null;
}

function blockNeedsHtml(node) {
	var align = node.attrs && node.attrs.textAlign;
	var spacing = node.attrs && node.attrs.spacing;
	return (align && align !== "left") || !!spacing;
}

function writeHtmlBlock(state, node, tag) {
	var align = node.attrs && node.attrs.textAlign;
	var spacing = node.attrs && node.attrs.spacing;
	var attrs = "";
	if (align && align !== "left") {
		attrs += ' style="text-align:' + align + '"';
	}
	if (spacing === "tight" || spacing === "relaxed") {
		attrs += ' data-spacing="' + spacing + '"';
	}
	state.write("<" + tag + attrs + ">");
	state.renderInline(node);
	state.write("</" + tag + ">\n\n");
}

function safeColor(color) {
	return /^#[0-9a-fA-F]{6}$/.test(color || "") ? color : "";
}

var HIGHLIGHTS = [
	{ name: "Yellow", value: "#fff3bf" },
	{ name: "Green", value: "#d3f9d8" },
	{ name: "Blue", value: "#d0ebff" },
	{ name: "Pink", value: "#ffdeeb" },
	{ name: "Orange", value: "#ffe8cc" }
];

function placeFormatBar(bar, host, formatHost) {
	if (formatHost) {
		if (bar.parentNode !== formatHost) {
			formatHost.appendChild(bar);
		}
		return;
	}
	var node = host && host.parentNode;
	while (node && node !== document.body) {
		if (node.classList && node.classList.contains("block-notes-scroll") && node.parentNode) {
			if (bar.parentNode !== node.parentNode || bar.nextSibling !== node) {
				node.parentNode.insertBefore(bar, node);
			}
			return;
		}
		node = node.parentNode;
	}
	if (host && host.parentNode && bar.parentNode !== host.parentNode) {
		host.parentNode.insertBefore(bar, host);
	}
}

function placeSwatches(swatches, button) {
	var rect = button.getBoundingClientRect();
	var width = swatches.offsetWidth || 180;
	var left = rect.left;
	if (left + width > window.innerWidth - 8) {
		left = Math.max(8, window.innerWidth - width - 8);
	}
	swatches.style.left = left + "px";
	swatches.style.top = (rect.bottom + 6) + "px";
}

function mountFormatBar(editor, host, options, readImage) {
	var bar = document.createElement("div");
	bar.className = "block-notes-format";
	bar.hidden = options.editable === false;
	placeFormatBar(bar, host, options.formatHost);
	var formatObserver = null;
	if (options.formatHost && typeof MutationObserver !== "undefined") {
		formatObserver = new MutationObserver(function () {
			if (!bar.isConnected && options.formatHost.isConnected) {
				options.formatHost.appendChild(bar);
			}
		});
		formatObserver.observe(options.formatHost, { childList: true });
	}

	var tracked = [];
	var headingSelect = document.createElement("select");
	headingSelect.className = "block-notes-format-select";
	headingSelect.title = "Heading";
	addOption(headingSelect, "0", "Paragraph");
	addOption(headingSelect, "1", "Heading 1");
	addOption(headingSelect, "2", "Heading 2");
	addOption(headingSelect, "3", "Heading 3");
	headingSelect.addEventListener("change", function () {
		var level = Number(headingSelect.value);
		var chain = editor.chain().focus();
		if (!level) {
			chain.setParagraph().run();
		} else {
			chain.setHeading({ level: level }).run();
		}
	});
	bar.appendChild(headingSelect);

	var spacingSelect = document.createElement("select");
	spacingSelect.className = "block-notes-format-select";
	spacingSelect.title = "Spacing";
	addOption(spacingSelect, "", "Normal");
	addOption(spacingSelect, "tight", "Tight");
	addOption(spacingSelect, "relaxed", "Relaxed");
	spacingSelect.addEventListener("change", function () {
		var type = editor.isActive("heading") ? "heading" : "paragraph";
		editor.chain().focus().updateAttributes(type, { spacing: spacingSelect.value || null }).run();
	});
	bar.appendChild(spacingSelect);

	bar.appendChild(iconButton(tracked, "fas fa-bold", "Bold", function () {
		return editor.isActive("bold");
	}, function () {
		editor.chain().focus().toggleBold().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-italic", "Italic", function () {
		return editor.isActive("italic");
	}, function () {
		editor.chain().focus().toggleItalic().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-underline", "Underline", function () {
		return editor.isActive("underline");
	}, function () {
		editor.chain().focus().toggleUnderline().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-strikethrough", "Strikethrough", function () {
		return editor.isActive("strike");
	}, function () {
		editor.chain().focus().toggleStrike().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-code", "Inline code", function () {
		return editor.isActive("code");
	}, function () {
		editor.chain().focus().toggleCode().run();
	}));

	var highlightWrap = document.createElement("div");
	highlightWrap.className = "block-notes-highlight";
	var highlightButton = iconButton(tracked, "fas fa-highlighter", "Highlight", function () {
		return editor.isActive("highlight");
	}, function () {
		swatches.hidden = !swatches.hidden;
	});
	var swatches = document.createElement("div");
	swatches.className = "block-notes-swatches";
	swatches.hidden = true;
	HIGHLIGHTS.forEach(function (color) {
		var swatch = document.createElement("button");
		swatch.type = "button";
		swatch.className = "block-notes-swatch";
		swatch.title = color.name;
		swatch.style.background = color.value;
		swatch.addEventListener("mousedown", function (event) {
			event.preventDefault();
		});
		swatch.addEventListener("click", function () {
			editor.chain().focus().setHighlight({ color: color.value }).run();
			swatches.hidden = true;
		});
		swatches.appendChild(swatch);
	});
	var clearSwatch = document.createElement("button");
	clearSwatch.type = "button";
	clearSwatch.className = "block-notes-swatch block-notes-swatch-clear";
	clearSwatch.title = "Remove highlight";
	clearSwatch.textContent = "×";
	clearSwatch.addEventListener("mousedown", function (event) {
		event.preventDefault();
	});
	clearSwatch.addEventListener("click", function () {
		editor.chain().focus().unsetHighlight().run();
		swatches.hidden = true;
	});
	swatches.appendChild(clearSwatch);
	highlightWrap.appendChild(highlightButton);
	document.body.appendChild(swatches);
	highlightButton.addEventListener("click", function () {
		if (!swatches.hidden) {
			placeSwatches(swatches, highlightButton);
		}
	});
	document.addEventListener("mousedown", onSwatchDismiss);
	bar.addEventListener("scroll", hideSwatches);
	bar.appendChild(highlightWrap);

	bar.appendChild(separator());
	bar.appendChild(iconButton(tracked, "fas fa-align-left", "Align left", function () {
		return currentAlign(editor) === "left";
	}, function () {
		editor.chain().focus().setTextAlign("left").run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-align-center", "Align center", function () {
		return currentAlign(editor) === "center";
	}, function () {
		editor.chain().focus().setTextAlign("center").run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-align-right", "Align right", function () {
		return currentAlign(editor) === "right";
	}, function () {
		editor.chain().focus().setTextAlign("right").run();
	}));

	bar.appendChild(separator());
	bar.appendChild(iconButton(tracked, "fas fa-list-ul", "Bullet list", function () {
		return editor.isActive("bulletList");
	}, function () {
		editor.chain().focus().toggleBulletList().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-list-ol", "Numbered list", function () {
		return editor.isActive("orderedList");
	}, function () {
		editor.chain().focus().toggleOrderedList().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-tasks", "Task list", function () {
		return editor.isActive("taskList");
	}, function () {
		editor.chain().focus().toggleTaskList().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-quote-left", "Quote", function () {
		return editor.isActive("blockquote");
	}, function () {
		editor.chain().focus().toggleBlockquote().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-file-code", "Code block", function () {
		return editor.isActive("codeBlock");
	}, function () {
		editor.chain().focus().toggleCodeBlock().run();
	}));

	bar.appendChild(separator());
	bar.appendChild(iconButton(tracked, "fas fa-minus", "Divider", function () {
		return false;
	}, function () {
		editor.chain().focus().setHorizontalRule().run();
	}));
	bar.appendChild(iconButton(tracked, "fas fa-table", "Table", function () {
		return editor.isActive("table");
	}, function () {
		editor.chain().focus().insertTable({ rows: 3, cols: 3, withHeaderRow: true }).run();
	}));
	var tableTools = mountTableTools(editor);
	bar.appendChild(tableTools.el);

	var fileInput = document.createElement("input");
	fileInput.type = "file";
	fileInput.accept = "image/png,image/jpeg,image/gif,image/webp";
	fileInput.hidden = true;
	fileInput.addEventListener("change", function () {
		var file = fileInput.files && fileInput.files[0];
		fileInput.value = "";
		if (!file || typeof options.uploadImage !== "function") {
			return;
		}
		readImage(file).then(function (payload) {
			return options.uploadImage(payload.filename, payload.base64, payload.mediaType);
		}).then(function (url) {
			if (url) {
				editor.chain().focus().setImage({ src: url, alt: file.name || "image" }).run();
			}
		}).catch(function (err) {
			console.error("Block notes: image upload failed", err);
		});
	});
	var imageButton = iconButton(tracked, "fas fa-image", "Add image", function () {
		return false;
	}, function () {
		fileInput.click();
	});
	imageButton.disabled = typeof options.uploadImage !== "function";
	bar.appendChild(imageButton);
	bar.appendChild(fileInput);

	bar.appendChild(iconButton(tracked, "fas fa-eraser", "Clear formatting", function () {
		return false;
	}, function () {
		editor.chain().focus().unsetAllMarks().clearNodes().run();
	}));

	var search = mountSearch(editor);
	bar.appendChild(search.button);
	bar.appendChild(search.panel);

	function refresh() {
		if (!bar.isConnected) {
			placeFormatBar(bar, host, options.formatHost);
		}
		tracked.forEach(function (entry) {
			entry.el.classList.toggle("is-active", !!entry.active());
		});
		if (document.activeElement !== headingSelect) {
			headingSelect.value = currentHeading(editor);
		}
		if (document.activeElement !== spacingSelect) {
			var attrs = editor.getAttributes(editor.isActive("heading") ? "heading" : "paragraph");
			spacingSelect.value = (attrs && attrs.spacing) || "";
		}
		tableTools.hidden = !editor.isActive("table");
	}

	document.addEventListener("keydown", onFindKey);
	function onFindKey(event) {
		if (!(event.metaKey || event.ctrlKey) || event.key.toLowerCase() !== "f") {
			return;
		}
		if (!editor.isEditable || !host.contains(document.activeElement) && document.activeElement !== search.input) {
			return;
		}
		event.preventDefault();
		search.open();
	}

	function hideSwatches() {
		swatches.hidden = true;
	}

	function onSwatchDismiss(event) {
		if (swatches.hidden) {
			return;
		}
		if (swatches.contains(event.target) || highlightWrap.contains(event.target)) {
			return;
		}
		hideSwatches();
	}

	refresh();
	return {
		refresh: refresh,
		setEditable: function (value) {
			bar.hidden = !value;
			if (!value) {
				hideSwatches();
				search.close();
			}
		},
		destroy: function () {
			document.removeEventListener("keydown", onFindKey);
			document.removeEventListener("mousedown", onSwatchDismiss);
			if (formatObserver) {
				formatObserver.disconnect();
				formatObserver = null;
			}
			search.destroy();
			swatches.remove();
			bar.remove();
		}
	};
}

function tableGlyph(kind) {
	var add = kind.indexOf("add") >= 0;
	var row = kind.indexOf("row") === 0;
	var bars = row
		? '<rect x="0.6" y="3.6" width="9.4" height="3.2" rx="0.7" fill="currentColor"/>' +
			'<rect x="0.6" y="8.6" width="9.4" height="3.2" rx="0.7" fill="currentColor" opacity="0.32"/>'
		: '<rect x="1.2" y="3.2" width="3.2" height="10" rx="0.7" fill="currentColor"/>' +
			'<rect x="5.8" y="3.2" width="3.2" height="10" rx="0.7" fill="currentColor" opacity="0.32"/>';
	var sign = add
		? '<path d="M20.4 5.2v7.6M16.6 9h7.6" stroke="#fff" stroke-width="2.2" stroke-linecap="round"/>'
		: '<path d="M16.4 9h8" stroke="#fff" stroke-width="2.3" stroke-linecap="round"/>';
	return '<svg class="block-notes-table-glyph" viewBox="0 0 28 18" aria-hidden="true">' +
		bars +
		'<circle cx="20.4" cy="9" r="6.5" fill="currentColor"/>' +
		sign +
		"</svg>";
}

function mountTableTools(editor) {
	var el = document.createElement("span");
	el.className = "block-notes-table-tools";
	el.hidden = true;
	function action(icon, title, run) {
		var button = document.createElement("button");
		button.type = "button";
		button.className = "block-notes-format-btn";
		button.innerHTML = icon;
		button.title = title;
		button.setAttribute("aria-label", title);
		button.addEventListener("mousedown", function (event) {
			event.preventDefault();
		});
		button.addEventListener("click", function (event) {
			event.preventDefault();
			run();
		});
		el.appendChild(button);
	}
	action(tableGlyph("row-add"), "Add a row below this cell", function () {
		editor.chain().focus().addRowAfter().run();
	});
	action(tableGlyph("row-remove"), "Remove this row", function () {
		editor.chain().focus().deleteRow().run();
	});
	action(tableGlyph("col-add"), "Add a column to the right", function () {
		editor.chain().focus().addColumnAfter().run();
	});
	action(tableGlyph("col-remove"), "Remove this column", function () {
		editor.chain().focus().deleteColumn().run();
	});
	action('<i class="fas fa-trash-alt"></i>', "Delete this table", function () {
		editor.chain().focus().deleteTable().run();
	});
	return {
		el: el,
		set hidden(value) {
			el.hidden = value;
		}
	};
}

function mountSearch(editor) {
	var matches = [];
	var index = 0;
	var button = document.createElement("button");
	button.type = "button";
	button.className = "block-notes-format-btn";
	button.title = "Find";
	button.innerHTML = '<i class="fas fa-search"></i>';
	var panel = document.createElement("div");
	panel.className = "block-notes-search";
	panel.hidden = true;
	var input = document.createElement("input");
	input.type = "search";
	input.className = "block-notes-search-input";
	input.placeholder = "Find";
	input.setAttribute("aria-label", "Find in notes");
	var count = document.createElement("span");
	count.className = "block-notes-search-count";
	var prev = searchStep("fas fa-chevron-up", "Previous match", function () {
		step(-1);
	});
	var next = searchStep("fas fa-chevron-down", "Next match", function () {
		step(1);
	});
	var close = searchStep("fas fa-times", "Close find", function () {
		closeSearch();
		editor.commands.focus();
	});
	panel.appendChild(input);
	panel.appendChild(count);
	panel.appendChild(prev);
	panel.appendChild(next);
	panel.appendChild(close);

	button.addEventListener("mousedown", function (event) {
		event.preventDefault();
	});
	button.addEventListener("click", function () {
		if (panel.hidden) {
			openSearch();
		} else {
			closeSearch();
		}
	});
	input.addEventListener("input", function () {
		index = 0;
		runQuery(true);
	});
	input.addEventListener("keydown", function (event) {
		if (event.key === "Enter") {
			event.preventDefault();
			step(event.shiftKey ? -1 : 1);
		} else if (event.key === "Escape") {
			event.preventDefault();
			closeSearch();
			editor.commands.focus();
		}
	});

	function openSearch() {
		panel.hidden = false;
		input.focus();
		input.select();
		runQuery(true);
	}

	function closeSearch() {
		panel.hidden = true;
		matches = [];
		count.textContent = "";
	}

	function runQuery(selectFirst) {
		matches = findMatches(editor, input.value);
		if (!matches.length) {
			index = 0;
			count.textContent = input.value ? "0" : "";
			return;
		}
		if (index >= matches.length) {
			index = 0;
		}
		count.textContent = (index + 1) + "/" + matches.length;
		if (selectFirst) {
			selectMatch();
		}
	}

	function step(delta) {
		if (!matches.length) {
			runQuery(true);
			return;
		}
		index = (index + delta + matches.length) % matches.length;
		count.textContent = (index + 1) + "/" + matches.length;
		selectMatch();
	}

	function selectMatch() {
		var match = matches[index];
		if (!match) {
			return;
		}
		editor.chain().setTextSelection(match).scrollIntoView().run();
		input.focus();
	}

	return {
		button: button,
		panel: panel,
		input: input,
		open: openSearch,
		close: closeSearch,
		destroy: function () {}
	};
}

function findMatches(editor, query) {
	var found = [];
	var needle = String(query || "");
	if (!needle) {
		return found;
	}
	var lower = needle.toLowerCase();
	editor.state.doc.descendants(function (node, pos) {
		if (!node.isText || !node.text) {
			return;
		}
		var text = node.text.toLowerCase();
		var from = 0;
		while (from <= text.length) {
			var at = text.indexOf(lower, from);
			if (at < 0) {
				break;
			}
			found.push({ from: pos + at, to: pos + at + needle.length });
			from = at + needle.length;
		}
	});
	return found;
}

function searchStep(icon, title, run) {
	var button = document.createElement("button");
	button.type = "button";
	button.className = "block-notes-format-btn";
	button.title = title;
	button.innerHTML = '<i class="' + icon + '"></i>';
	button.addEventListener("mousedown", function (event) {
		event.preventDefault();
	});
	button.addEventListener("click", function (event) {
		event.preventDefault();
		run();
	});
	return button;
}

function addOption(select, value, label) {
	var option = document.createElement("option");
	option.value = value;
	option.textContent = label;
	select.appendChild(option);
}

function separator() {
	var rule = document.createElement("span");
	rule.className = "block-notes-format-sep";
	return rule;
}

function iconButton(tracked, icon, title, active, run) {
	var button = document.createElement("button");
	button.type = "button";
	button.className = "block-notes-format-btn";
	button.title = title;
	button.innerHTML = '<i class="' + icon + '"></i>';
	button.addEventListener("mousedown", function (event) {
		event.preventDefault();
	});
	button.addEventListener("click", function (event) {
		event.preventDefault();
		run();
	});
	tracked.push({ el: button, active: active });
	return button;
}

function currentHeading(editor) {
	if (editor.isActive("heading", { level: 1 })) return "1";
	if (editor.isActive("heading", { level: 2 })) return "2";
	if (editor.isActive("heading", { level: 3 })) return "3";
	return "0";
}

function currentAlign(editor) {
	var type = editor.isActive("heading") ? "heading" : "paragraph";
	var attrs = editor.getAttributes(type);
	return (attrs && attrs.textAlign) || "left";
}

module.exports = {
	createBlockNotesEditor: createBlockNotesEditor
};
