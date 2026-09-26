package edu.duke.bartesaghi.micromon.mongo

import org.bson.Document


/**
 * These seem not to be built-into the MongoDB client library for some reason
 * See: https://www.mongodb.com/docs/manual/meta/aggregation-quick-reference/#operator-expressions
 */
object AggregationOperator {

	object Array {

		fun size(fieldName: String) =
			Document().apply {
				this["\$size"] = "\$$fieldName"
			}

		fun sizeOrEmpty(fieldName: String) =
			Document().apply {
				this["\$size"] = Document().apply {
					this["\$ifNull"] = listOf("\$$fieldName", emptyList<Any>())
				}
			}
	}

	object Object {

		fun keyCountOrZero(fieldName: String) =
			Document().apply {
				this["\$size"] = Document().apply {
					this["\$objectToArray"] = Document().apply {
						this["\$ifNull"] = listOf("\$$fieldName", Document())
					}
				}
			}
	}
}
