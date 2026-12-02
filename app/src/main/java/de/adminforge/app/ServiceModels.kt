package de.adminforge.app

data class Category(
    val name: String,
    val services: List<Service>
)

data class Service(
    val name: String,
    val iconUrl: String,
    val description: String,
    val link: String,
    /** adminForge detail page ("Mehr lesen"), empty if the service has none. */
    val detailUrl: String = "",
    /** ⚡ in the catalog title: high-availability service. */
    val highlyAvailable: Boolean = false,
    /** 🔐/🔒 in the catalog title: login with the adminForge account (SSO). */
    val needsAccount: Boolean = false,
    /** 📢 in the catalog title: recommendation of a third-party offer. */
    val recommended: Boolean = false,
    /** ⏳ in the catalog title: service is being shut down (date is in the description). */
    val shuttingDown: Boolean = false,
    val isNew: Boolean = false
)
