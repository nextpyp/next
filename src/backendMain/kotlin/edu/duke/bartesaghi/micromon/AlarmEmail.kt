package edu.duke.bartesaghi.micromon


object AlarmEmail {

	private val pattern = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

	fun isValidAddress(email: String): Boolean {
		val trimmed = email.trim()
		return trimmed.isNotEmpty() && pattern.matches(trimmed)
	}

	/**
	 * Send an alarm email via the configured sendmail command.
	 * Returns null on success (or when send was attempted), or an error message.
	 */
	fun send(email: Email, to: String, subject: String, body: String): String? {
		if (!isValidAddress(to)) {
			return "Invalid email address"
		}
		if (email.cmd == null) {
			return "Email is not configured (web.sendmail)"
		}
		return try {
			email.send(to.trim(), subject, body)
			null
		} catch (t: Throwable) {
			t.message ?: "Email send failed"
		}
	}
}
