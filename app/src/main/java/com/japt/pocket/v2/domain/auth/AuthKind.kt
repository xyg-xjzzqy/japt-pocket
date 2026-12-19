package com.japt.pocket.v2.domain.auth

/**
 * 学校两套可联动的身份。
 * - [CAS]：联奕统一身份认证，负责校园速览、一卡通、学生请假、办事大厅、图书借阅；
 *   同时可签发教务专用票据，免密换取新教务会话。
 * - [ZF]：正方教务身份，负责教务系统、课表、成绩、空闲教室；支持 CAS 票据免密或教务本地密码直登。
 */
enum class AuthKind(
    val displayName: String,
    val shortLabel: String,
    val scopeNote: String,
) {
    CAS(
        displayName = "统一身份认证",
        shortLabel = "校园门户",
        scopeNote = "校园速览 · 一卡通 · 图书 · 请假",
    ),
    ZF(
        displayName = "正方教务系统",
        shortLabel = "教务系统",
        scopeNote = "课表同步 · 成绩 · 空闲教室",
    ),
}
