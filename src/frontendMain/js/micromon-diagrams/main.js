
import * as React from "react";
import * as _ from 'lodash';
import {
	NodeModel,
	DefaultPortModel,
	PortWidget,
	DragNewLinkState,
	DragDiagramItemsState,
	PortModel,
	DefaultLinkFactory,
	DefaultLinkModel
} from "@projectstorm/react-diagrams";
import {
	AbstractReactFactory,
	Action,
	InputType,
	State,
	DragCanvasState,
	SelectionBoxState
} from "@projectstorm/react-canvas-core";
import { Rectangle } from "@projectstorm/geometry";


// just enough glue code to allow our Kotlin code to use the ReactDiagrams library
// since the Kotlin/JS compiler can't extend ES2015 classes directly ;_;

export class NodeType {

	constructor(id, name, iconClass) {
		this.id = id;
		this.name = name;
		this.iconClass = iconClass;
	}

	model() {
		return new MicromonNodeModel(this)
	}
}

export function nodeType(id, name, iconClass,) {
	return new NodeType(id, name, iconClass);
}

class MicromonNodeModel extends NodeModel {

	constructor(type) {
		super({
			type: type.id,
			name: type.name
		});
		this.counter = 0;
		this.name = type.name;
		this.type = type;
		this.buttons = [];
		this.content = [];
		this.hasSize = false;
		this.sizeListener = null;
		this.inputsExclusive = true;
		this.onTitleMouseDown = null;
		this.onTitleMouseUp = null;
		this.onTitleDoubleClick = null;
		this.selected = false;
		// NOTE: isSelected() and setSelected() in the BaseModel ancestor class are used internally
		//   by the diagram and are unrelated to this selected property, which is used by Micromon
		this.invalid = false;
	}

	setButtons(... elems) {
		this.buttons = elems;
		this.markDirty();
	}

	setContent(... elems) {
		this.content = elems;
		this.markDirty();
	}

	/**
	 * Values for buttons and content can't be serialized (they're components),
	 * so increment a counter (that can be serialized) to enable reactivity for these properties.
	 */
	markDirty() {
		this.counter += 1;
	}

	addPort(isIn, name, label) {
		let port = new DefaultPortModel({
			in: isIn,
			name: name,
			label: label
		});
		super.addPort(port);
		return port;
	}

	addInPort(name, label) {
		return this.addPort(true, name, label);
	}

	addOutPort(name, label) {
		return this.addPort(false, name, label);
	}

	updateDimensions(dims) {
		super.updateDimensions(dims)
		this.hasSize = true;
		if (this.sizeListener) {
			this.sizeListener()
			this.sizeListener = null;
		}
	}

	onSize(listener) {
		if (this.hasSize) {
			listener();
		} else {
			this.sizeListener = listener;
		}
	}

	// NOTE: need to add our state into the serialize/deserialize methods to get reactivity
	// see: https://github.com/projectstorm/react-diagrams/issues/585

	serialize() {
		return {
			... super.serialize(),
			counter: this.counter,
			name: this.name,
			selected: this.selected,
			invalid: this.invalid
		};
	}

	deserialize(event, engine) {
		super.deserialize(event, engine);
		this.counter = event.data.counter;
		this.name = event.data.name;
		this.selected = event.data.selected;
		this.invalid = event.data.invalid;
	}
}


function div(className, ... children) {
	return divEx({ className }, ... children);
}

function divEx(attributes, ... children) {
	return React.createElement("div", attributes, ... children);
}

function span(className, ... children) {
	return spanEx({ className }, ... children);
}

function spanEx(attributes, ... children) {
	return React.createElement("span", attributes, ... children);
}


class MicromonNodeComponent extends React.Component {

	render() {
		let inPorts = _.filter(this.props.node.getPorts(), (port) => port.options.in);
		let outPorts = _.filter(this.props.node.getPorts(), (port) => !port.options.in);
		let classNames = [];
		if (this.props.node.selected) {
			classNames.push("selected");
		}
		if (this.props.node.invalid) {
			classNames.push("invalid");
		}
		return div(classNames.length > 0 ? classNames.join(" ") : undefined,
			div("title",
				divEx({
					className: "title-label",
					onMouseDown: this.props.node.onTitleMouseDown,
					onMouseUp: this.props.node.onTitleMouseUp,
					onDoubleClick: (event) => {
						if (event) {
							event.preventDefault();
							event.stopPropagation();
						}
						if (this.props.node.onTitleDoubleClick) {
							this.props.node.onTitleDoubleClick();
						}
					},
					title: "Double-click to edit block settings"
				},
					spanEx({
						className: "icon " + this.props.node.type.iconClass,
						title: this.props.node.type.name
					}),
					span("text", this.props.node.name)
				),
				span("buttons", ... this.props.node.buttons)
			),
			div("content", ... this.props.node.content),
			div("ports",
				div("left-ports",
					_.map(inPorts, (port) => {

						// if input ports are exclusive, then only show connected input ports
						let style = undefined;
						if (this.props.node.inputsExclusive && Object.keys(port.getLinks()).length <= 0) {
							style = {
								display: 'none'
							};
						}

						return divEx({
							className: "left-port",
							key: port.getID(),
							style
						},
							React.createElement(PortWidget, {
								className: "in-port",
								engine: this.props.engine,
								port: port
							}),
							div("name", port.options.label)
						);
					})
				),
				div("center-ports"),
				div("right-ports",
					_.map(outPorts, (port) => {
						return divEx({
							className: "right-port",
							key: port.getID(),
							onMouseDown: (event) => {
								// handle the whole output row (label + port); stop the diagram
								// from seeing the same gesture twice (port widget + row)
								event.stopPropagation();
								firePortMouseDown(port);
							}
						},
							div("name", port.options.label),
							React.createElement(PortWidget, {
								className: "out-port",
								engine: this.props.engine,
								port: port,
								style: {
									pointerEvents: "none"
								}
							})
						);
					})
				)
			)
		);
	}
}

export function registerNodeFactory(engine, type) {
	let Factory = class extends AbstractReactFactory {

		constructor() {
			super(type.id);
		}

		generateModel(event) {
			return type.model();
		}

		generateReactWidget(event) {
			return React.createElement(MicromonNodeComponent, { engine: this.engine, node: event.model });
		}
	};
	engine.getNodeFactories().registerFactory(new Factory())
}

let mouseDownHandler = null;
let selectionChangedHandler = null;

function firePortMouseDown(port) {
	if (mouseDownHandler) {
		mouseDownHandler(port);
	}
}

/**
 * Area selection that updates Micromon's node.selected property (not react-diagrams setSelected).
 */
class MicromonSelectionBoxState extends SelectionBoxState {

	fireMouseMoved(event) {
		this.layer.setBox(this.getBoxDimensions(event));

		const relative = this.engine.getRelativeMousePoint({
			clientX: this.initialX,
			clientY: this.initialY
		});
		if (event.virtualDisplacementX < 0) {
			relative.x -= Math.abs(event.virtualDisplacementX);
		}
		if (event.virtualDisplacementY < 0) {
			relative.y -= Math.abs(event.virtualDisplacementY);
		}
		const rect = new Rectangle(
			relative,
			Math.abs(event.virtualDisplacementX),
			Math.abs(event.virtualDisplacementY)
		);

		for (let model of this.engine.getModel().getSelectionEntities()) {
			if (!(model instanceof MicromonNodeModel) || !model.getBoundingBox) {
				continue;
			}
			const bounds = model.getBoundingBox();
			const fullyInside = rect.containsPoint(bounds.getTopLeft())
				&& rect.containsPoint(bounds.getBottomRight());
			model.selected = fullyInside;
		}

		this.engine.repaintCanvas();
	}

	deactivated(next) {
		super.deactivated(next);
		if (selectionChangedHandler) {
			selectionChangedHandler();
		}
	}
}

/**
 * Default diagram interactions except:
 * - left drag on empty canvas always pans (no shift-to-select)
 * - right drag on empty canvas area-selects blocks
 */
class MicromonDiagramState extends State {

	constructor() {
		super({
			name: 'micromon-diagram'
		});
		this.dragCanvas = new DragCanvasState();
		this.dragNewLink = new DragNewLinkState();
		this.dragItems = new DragDiagramItemsState();
		this.selectionBox = new MicromonSelectionBoxState();

		this.registerAction(
			new Action({
				type: InputType.MOUSE_DOWN,
				fire: (event) => {
					const element = this.engine.getActionEventBus().getModelForEvent(event);
					const button = event.event.button;

					if (!element) {
						if (button === 2) {
							event.event.preventDefault();
							this.transitionWithEvent(this.selectionBox, event);
						} else if (button === 0) {
							// Stop the browser from treating canvas pan as a text/image selection.
							event.event.preventDefault();
							this.transitionWithEvent(this.dragCanvas, event);
						}
						return;
					}

					if (button !== 0) {
						return;
					}

					event.event.preventDefault();
					if (element instanceof PortModel) {
						this.transitionWithEvent(this.dragNewLink, event);
					} else {
						this.transitionWithEvent(this.dragItems, event);
					}
				}
			})
		);
	}
}

/** Soft-chip ports + matching connection stroke (see --diagram-link in micromon.css). */
const DIAGRAM_LINK_COLOR = '#007bff';
const DIAGRAM_LINK_SELECTED = '#0056b3';
const DIAGRAM_LINK_WIDTH = 2;

class MicromonLinkFactory extends DefaultLinkFactory {
	generateModel() {
		return new DefaultLinkModel({
			color: DIAGRAM_LINK_COLOR,
			selectedColor: DIAGRAM_LINK_SELECTED,
			width: DIAGRAM_LINK_WIDTH
		});
	}
}

export function configureDiagramInteractions(engine) {
	const sm = engine.getStateMachine();
	const oldState = sm.getCurrentState();
	const newState = new MicromonDiagramState();

	// Replace the default state in-place. popState() on a single-item stack calls
	// setState(undefined) and crashes the engine.
	if (oldState) {
		oldState.deactivated(newState);
	}
	newState.setEngine(engine);
	sm.stateStack = [newState];
	sm.currentState = newState;
	newState.activated(oldState);

	// Replace default link factory so new / dragged links match port dots
	engine.getLinkFactories().registerFactory(new MicromonLinkFactory());

	engine.registerListener({
		canvasReady: () => {
			const canvas = engine.getCanvas();
			if (canvas) {
				canvas.addEventListener("contextmenu", (e) => e.preventDefault());
				canvas.addEventListener("selectstart", (e) => e.preventDefault());
				canvas.addEventListener("dragstart", (e) => e.preventDefault());
			}
		}
	});
}

export function setSelectionChangedHandler(callback) {
	selectionChangedHandler = callback;
}

export function registerAction(engine, type, callback) {
    let state = engine.getStateMachine().getCurrentState();
	if (type === InputType.MOUSE_DOWN) {
		mouseDownHandler = callback;
	}
    state.registerAction(
    	new Action({
    		type: type,
    		fire: function (event) {
    			let target = engine.getActionEventBus().getModelForEvent(event);
    			callback(target);
    		}
    	})
    )
}
