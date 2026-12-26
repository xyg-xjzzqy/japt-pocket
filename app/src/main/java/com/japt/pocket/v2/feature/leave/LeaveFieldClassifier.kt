package com.japt.pocket.v2.feature.leave

internal enum class LeaveTextFieldRole {
    PHONE,
    CONTACT_NAME,
    GENERAL,
}

/**
 * 精准区分请假表单中的「联系人姓名」与「电话/手机号」字段，
 * 避免“紧急联系人姓名”因包含“联系”被误判为电话而错配电话图标和数字键盘。
 */
internal fun classifyLeaveTextFieldRole(label: String, key: String): LeaveTextFieldRole {
    val cleanLabel = label.trim()
    val lowerKey = key.trim().lowercase()
    val hasPhoneWord = cleanLabel.contains("电话") ||
        cleanLabel.contains("手机") ||
        cleanLabel.contains("号码") ||
        cleanLabel.contains("联系方式") ||
        cleanLabel.contains("座机")
    val hasNameWord = cleanLabel.contains("姓名") ||
        cleanLabel.contains("名字") ||
        ((cleanLabel.contains("联系人") || cleanLabel.contains("家长") || cleanLabel.contains("监护人")) && !hasPhoneWord)
    if (hasNameWord) return LeaveTextFieldRole.CONTACT_NAME

    val keyLooksPhone = (lowerKey.contains("phone") || lowerKey.contains("tel") || lowerKey.contains("mobile") || lowerKey.contains("dh")) &&
        !lowerKey.contains("name") && !lowerKey.contains("xm")
    val keyLooksName = (lowerKey.contains("lxr") || lowerKey.contains("contact")) &&
        (lowerKey.contains("name") || lowerKey.contains("xm") || (!keyLooksPhone && !hasPhoneWord))
    if (keyLooksName) return LeaveTextFieldRole.CONTACT_NAME

    if (hasPhoneWord || keyLooksPhone) return LeaveTextFieldRole.PHONE
    return LeaveTextFieldRole.GENERAL
}
