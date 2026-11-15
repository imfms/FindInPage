package dev.findinpage

/** Made-up text for the demo pages: a membership agreement in which a few words recur far apart. */
object DemoContent {

    const val TITLE = "会员服务协议（示例）"

    val sections: List<Pair<String, List<String>>> = listOf(
        "一、服务说明" to listOf(
            "欢迎你开通会员服务。本协议是你与平台之间就会员服务的开通、使用、续费及退款等事项订立的约定，请在开通前完整阅读。",
            "会员服务属于数字化权益，开通后即时生效。权益、扣费记录与退款进度，都可以在“我的 → 会员中心”查看。",
        ),
        "二、开通与支付" to listOf(
            "开通前请确认套餐与价格；支付完成后如需退款，按本协议第七条办理。你可以通过应用内支付或第三方支付平台开通，支付成功后权益通常很快到账；如长时间未到账，请不要重复支付，可联系客服核实订单状态。",
            "因重复支付产生的多余款项，核实后将原路退回，不影响你已开通的会员权益。",
        ),
        "三、会员权益" to listOf(
            "会员权益包括免广告、专属内容、离线下载与多设备登录等。具体权益以会员中心页面的展示为准，平台可能根据运营情况调整权益内容，并提前在应用内公告。",
            "会员权益仅限本账号使用，不得转让、出租或出借给他人。若发现账号存在共享、倒卖等异常使用行为，平台有权暂停该账号的会员权益。",
        ),
        "四、自动续费" to listOf(
            "如果你选择了连续包月、连续包季或连续包年，即表示你授权平台在每个计费周期到期前，从你绑定的支付账户中扣除下一周期的费用。",
            "你可以随时在会员中心或支付平台的“自动续费管理”中关闭自动续费。关闭后，已生效的会员周期不受影响，到期后不再扣费。",
            "自动续费的价格可能调整。调整前，平台会通过应用内消息或短信通知你；如不同意新的价格，可以在下一次扣费前关闭自动续费。",
        ),
        "五、优惠与活动" to listOf(
            "平台会不定期推出折扣、赠送时长等优惠活动。活动规则以活动页面的说明为准，不同活动之间通常不可叠加使用。",
            "通过活动获赠的会员时长，将在当前会员到期后自动顺延，不可折现，也不可转赠。",
        ),
        "六、账号与设备" to listOf(
            "同一会员账号可在多台设备上登录，但同时在线使用的设备数量有限，具体以会员中心的说明为准。更换设备无需重新购买，使用原账号登录即可恢复权益。",
            "请妥善保管账号与密码。因主动泄露、出借账号造成的损失，由你自行承担。",
        ),
        "七、退订与退款" to listOf(
            "会员服务属于数字化商品，一经开通，原则上不支持无理由退款。但出现以下情形之一时，你可以申请退款：自动续费扣费后短时间内且未使用任何会员权益；因平台原因导致会员权益长时间无法使用。",
            "退款申请可在“会员中心 → 订单记录”中提交。平台审核通过后，款项原路退回，到账时间以支付平台为准。",
            "退款完成后，对应周期的会员权益立即终止，已发放的赠品、优惠券一并失效。",
        ),
        "八、发票" to listOf(
            "你可以在订单完成后申请电子发票。发票金额以实际支付金额为准，优惠券、积分抵扣的部分不计入开票金额。",
        ),
        "九、未成年人保护" to listOf(
            "未成年人应在监护人的陪同和同意下开通会员。监护人如发现未成年人未经同意开通，可凭有效证明联系客服处理。",
        ),
        "十、隐私与数据" to listOf(
            "为提供会员服务，平台需要处理你的账号信息、订单信息与设备信息。处理的目的、方式和范围，以隐私政策的说明为准。",
            "你可以在“设置 → 隐私”中查看、更正或导出自己的数据，也可以申请注销账号。注销后，尚未到期的会员权益将一并终止。",
        ),
        "十一、协议变更与终止" to listOf(
            "平台可能根据法律法规或业务调整修改本协议，并在生效前公示。你继续使用会员服务，即视为接受修改后的协议。",
            "若你严重违反本协议，平台有权提前终止会员服务，已支付的费用不予退款。",
        ),
        "十二、联系我们" to listOf(
            "如对本协议有任何疑问，可通过应用内“帮助与反馈”联系在线客服。",
        ),
    )

    /** Order states for the list page; "退款成功" comes up every ninth row. */
    fun orderStatus(n: Int): String = when {
        n % 9 == 4 -> "退款成功"
        n % 5 == 0 -> "待付款"
        n % 3 == 0 -> "已签收"
        n % 2 == 0 -> "已发货"
        else -> "已完成"
    }

    fun html(): String {
        val body = StringBuilder()
        for ((name, paragraphs) in sections) {
            body.append("<h2>").append(name).append("</h2>")
            for (p in paragraphs) body.append("<p>").append(p).append("</p>")
        }
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
              body { margin: 0; padding: 64px 20px 140px; font: 16px/1.75 sans-serif; color: #24262B; }
              header { position: fixed; top: 0; left: 0; right: 0; height: 48px; line-height: 48px; padding: 0 20px;
                       background: #fff; border-bottom: 1px solid #ECECEE; font-weight: bold; }
              h1 { font-size: 24px; margin: 0 0 8px; }
              h2 { font-size: 18px; margin: 28px 0 10px; }
              p { margin: 0 0 12px; }
              a { color: #3D5A80; }
            </style>
            </head>
            <body>
            <header>帮助中心 · 退款与售后</header>
            <h1>$TITLE</h1>
            <p>网页版。<a href="#refund">跳到退款规则</a></p>
            $body
            <p id="refund">以上就是全部内容。</p>
            </body>
            </html>
        """.trimIndent()
    }
}
