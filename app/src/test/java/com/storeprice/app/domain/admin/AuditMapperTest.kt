package com.storeprice.app.domain.admin

import com.storeprice.app.domain.model.EmployeeRole
import org.junit.Assert.assertEquals
import org.junit.Test

class AuditMapperTest {

    private val employees = listOf(
        EmployeeAccount("admin-1", "Администратор", EmployeeRole.ADMIN, true),
        EmployeeAccount("employee-1", "Сотрудник", EmployeeRole.EMPLOYEE, true),
    )

    @Test
    fun `product price change is formatted with old and new price`() {
        val items = AuditMapper.map(
            listOf(
                AuditEntry(
                    id = "1",
                    action = "update",
                    actorId = "admin-1",
                    createdAt = 10,
                    details = mapOf(
                        "old_name" to "Молоко",
                        "new_name" to "Молоко 3,2%",
                        "old_price_kzt" to "500",
                        "new_price_kzt" to "750",
                    ),
                ),
            ),
            employees,
        )

        val item = items.single()
        assertEquals(AuditKind.PRODUCT_PRICE_CHANGED, item.kind)
        assertEquals(listOf("Молоко 3,2%", "500 ₸", "750 ₸"), item.args)
    }

    @Test
    fun `product rename without price change is a regular update`() {
        val item = AuditMapper.map(
            listOf(
                AuditEntry(
                    id = "1",
                    action = "update",
                    actorId = "admin-1",
                    createdAt = 10,
                    details = mapOf(
                        "old_name" to "Старое",
                        "new_name" to "Новое",
                        "old_price_kzt" to "500",
                        "new_price_kzt" to "500",
                    ),
                ),
            ),
            employees,
        ).single()

        assertEquals(AuditKind.PRODUCT_UPDATED, item.kind)
        assertEquals(listOf("Новое"), item.args)
    }

    @Test
    fun `profile actions use employee display names`() {
        val items = AuditMapper.map(
            listOf(
                AuditEntry(
                    id = "1",
                    action = "profile_update",
                    actorId = "admin-1",
                    createdAt = 10,
                    details = mapOf("target_user_id" to "employee-1", "is_active" to "false"),
                ),
                AuditEntry(
                    id = "2",
                    action = "profile_update",
                    actorId = "admin-1",
                    createdAt = 11,
                    details = mapOf("target_user_id" to "employee-1", "role" to "admin"),
                ),
                AuditEntry(
                    id = "3",
                    action = "profile_update",
                    actorId = "admin-1",
                    createdAt = 12,
                    details = mapOf(
                        "target_user_id" to "new-id",
                        "target_name" to "Новый",
                        "created" to "true",
                    ),
                ),
                AuditEntry(
                    id = "4",
                    action = "profile_update",
                    actorId = "admin-1",
                    createdAt = 13,
                    details = mapOf(
                        "target_user_id" to "employee-1",
                        "password_reset" to "true",
                    ),
                ),
            ),
            employees,
        )

        assertEquals(AuditKind.EMPLOYEE_DEACTIVATED, items[0].kind)
        assertEquals(listOf("Сотрудник"), items[0].args)
        assertEquals(AuditKind.EMPLOYEE_ROLE_CHANGED, items[1].kind)
        assertEquals(listOf("Сотрудник", "admin"), items[1].args)
        assertEquals(AuditKind.EMPLOYEE_CREATED, items[2].kind)
        assertEquals(listOf("Новый"), items[2].args)
        assertEquals(AuditKind.EMPLOYEE_PASSWORD_RESET, items[3].kind)
    }

    @Test
    fun `product create delete restore and unknown actions are mapped`() {
        val items = AuditMapper.map(
            listOf(
                AuditEntry("1", "create", "u", 1, mapOf("name" to "Хлеб")),
                AuditEntry("2", "delete", "u", 2, mapOf("new_name" to "Хлеб")),
                AuditEntry("3", "restore", "u", 3, mapOf("new_name" to "Хлеб")),
                AuditEntry("4", "hard_delete", "u", 4, mapOf("name" to "Хлеб")),
                AuditEntry("5", "something_new", "u", 5, emptyMap()),
            ),
            employees,
        )

        assertEquals(AuditKind.PRODUCT_CREATED, items[0].kind)
        assertEquals(AuditKind.PRODUCT_DELETED, items[1].kind)
        assertEquals(AuditKind.PRODUCT_RESTORED, items[2].kind)
        assertEquals(AuditKind.PRODUCT_HARD_DELETED, items[3].kind)
        assertEquals(AuditKind.UNKNOWN, items[4].kind)
        assertEquals(listOf("something_new"), items[4].args)
    }
}
