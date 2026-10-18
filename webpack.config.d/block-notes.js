var fs = require("fs");
var path = require("path");

function firstExisting(candidates) {
	for (var i = 0; i < candidates.length; i++) {
		if (fs.existsSync(candidates[i])) {
			return candidates[i];
		}
	}
	return candidates[0];
}

config.resolve = config.resolve || {};
var alias = config.resolve.alias || {};
alias["block-notes-editor"] = path.resolve(__dirname, "../../../../src/frontendMain/js/block-notes-editor.js");
// The package is "type": "module", so webpack leaves require() inside the UMD
// build as a runtime call. That call returns undefined, and core.Extension throws.
alias["tiptap-markdown"] = firstExisting([
	path.resolve(__dirname, "node_modules/tiptap-markdown/dist/tiptap-markdown.es.js"),
	path.resolve(__dirname, "../../node_modules/tiptap-markdown/dist/tiptap-markdown.es.js")
]);
config.resolve.alias = alias;
var modules = config.resolve.modules || ["node_modules"];
config.resolve.modules = modules.concat([
	path.resolve(__dirname, "node_modules"),
	path.resolve(__dirname, "../../node_modules")
]);
