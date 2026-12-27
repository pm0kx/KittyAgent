package com.kitty.agent.ui.settings.skills

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kitty.agent.agent.skill.market.InstallStage
import com.kitty.agent.agent.skill.market.MarketSkill
import com.kitty.agent.agent.skill.market.MarketSkillDetail
import com.kitty.agent.agent.skill.market.MarketSource
import com.kitty.agent.agent.skill.market.SecurityGate
import com.kitty.agent.agent.skill.market.SecurityHint
import com.kitty.agent.agent.skill.market.SecurityLevel
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.components.SearchFieldSurface
import com.kitty.agent.ui.settings.SettingsViewModel
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsTopBar
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PUZZLE: ImageVector = Icons.Filled.Extension

/** 统一的拼图块技能图标（原型：无专属图标，统一拼图块 + 灰阶）。 */
@Composable
internal fun SkillPuzzleIcon(size: Int = 44, showBadge: Boolean = false, badge: String? = null) {
    val colors = DsTheme.colors
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size * 0.29).dp))
            .background(Color(0xFFECEBF0)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            PUZZLE,
            contentDescription = null,
            tint = Color(0xFF5F5C64),
            modifier = Modifier.size((size * 0.52).dp),
        )
        if (showBadge && !badge.isNullOrBlank()) {
            Text(badge.take(1), fontSize = 9.sp, color = colors.brand, fontWeight = FontWeight.Bold)
        }
    }
}

/** 市场技能图标：有真实图标（SkillHub iconUrl）则加载显示，否则回退拼图图标。 */
@Composable
private fun MarketSkillIcon(url: String?, size: Int) {
    if (url.isNullOrBlank()) {
        SkillPuzzleIcon(size = size)
        return
    }
    var bitmap by remember(url) { mutableStateOf(iconCache[url]) }
    LaunchedEffect(url) {
        if (bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                com.kitty.agent.agent.skill.market.MarketHttp.getBytes(url).let { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
        }
        if (loaded != null) iconCache[url] = loaded
        bitmap = loaded
    }
    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size.dp)
                .clip(RoundedCornerShape((size * 0.29).dp)),
        )
    } else {
        // 加载中或加载失败：维持拼图占位，避免布局跳动
        SkillPuzzleIcon(size = size)
    }
}

/** 图标内存缓存：会话内避免重复下载同一张图。 */
private val iconCache = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()

/** 安全徽章：✓安全 / ⚠有分歧 / ⚠可疑 / 未验证。 */
@Composable
private fun SecurityBadge(hint: SecurityHint) {
    val colors = DsTheme.colors
    val (text, fg, bg) = when (hint.level) {
        SecurityLevel.SAFE -> Triple("✓ 安全", colors.success, colors.success.copy(alpha = 0.12f))
        SecurityLevel.SUSPICIOUS -> Triple("⚠ 可疑", colors.danger, colors.danger.copy(alpha = 0.12f))
        SecurityLevel.MIXED -> Triple("⚠ 有分歧", colors.warning, colors.warning.copy(alpha = 0.14f))
        SecurityLevel.UNKNOWN -> Triple("未验证", colors.textTertiary, colors.search)
    }
    Text(
        text,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Medium,
        color = fg,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * 技能市场页：平台 Tab（SkillHub / ClawHub）+ 搜索 + 技能卡片 + 安装按钮。
 * 点击卡片进入详情页（在本页内切换，不改导航栈）。
 */
@Composable
internal fun SkillMarketPage(
    vm: SettingsViewModel,
    onBack: () -> Unit,
    onInstalled: (List<String>) -> Unit = {},
) {
    val colors = DsTheme.colors
    val scope = rememberCoroutineScope()
    val skills by vm.marketSkills.collectAsStateWithLifecycle()
    val loading by vm.marketLoading.collectAsStateWithLifecycle()
    val error by vm.marketError.collectAsStateWithLifecycle()
    val localSkills by vm.skills.collectAsStateWithLifecycle()
    val installedNames = remember(localSkills) { localSkills.map { it.name }.toSet() }

    // 进入市场页时刷新本地技能，保证「已安装」状态准确
    LaunchedEffect(Unit) { vm.reloadSkills() }

    var platform by remember { mutableStateOf(MarketSource.SKILLHUB) }
    var query by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var detailSkill by remember { mutableStateOf<MarketSkill?>(null) }
    var detail by remember { mutableStateOf<MarketSkillDetail?>(null) }
    var detailLoading by remember { mutableStateOf(false) }

    LaunchedEffect(platform, submittedQuery) {
        vm.loadMarket(platform, submittedQuery)
    }

    // 输入防抖：去掉搜索按钮后，输入即自动搜索
    LaunchedEffect(query) {
        delay(300)
        submittedQuery = query.trim()
    }

    if (detailSkill != null) {
        LaunchedEffect(detailSkill) {
            detailLoading = true
            detail = vm.marketDetail(detailSkill!!).getOrNull()
            detailLoading = false
        }
        SkillDetailView(
            skill = detail?.skill ?: detailSkill!!,
            detail = detail,
            loading = detailLoading,
            installedNames = installedNames,
            onBack = { detailSkill = null },
            vm = vm,
            scope = scope,
            onInstalled = onInstalled,
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        SettingsTopBar(title = "技能市场", onBack = onBack)

        // 平台 Tab
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            MarketSource.values().forEach { source ->
                val selected = source == platform
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            platform = source
                            submittedQuery = ""
                            query = ""
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        source.label,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) colors.brand else colors.textSecondary,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Box(
                        Modifier
                            .height(2.5.dp)
                            .width(48.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (selected) colors.brand else Color.Transparent),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        // 搜索：统一胶囊搜索框，框内带搜索图标；输入即搜（防抖），回车也能提交
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            SearchFieldSurface(modifier = Modifier.fillMaxWidth()) {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, color = colors.textPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submittedQuery = query.trim() }),
                    cursorBrush = SolidColor(colors.brand),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    "搜索技能",
                                    fontSize = 13.sp,
                                    color = colors.textTertiary,
                                    maxLines = 1,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionLabel("全部技能")

        when {
            loading -> Box(
                Modifier.fillMaxWidth().padding(40.dp),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator(color = colors.brand) }

            error != null -> Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(error ?: "", fontSize = 12.sp, color = colors.danger)
                Spacer(Modifier.height(10.dp))
                Text(
                    "重试",
                    fontSize = 12.sp,
                    color = colors.brand,
                    modifier = Modifier.clickable { vm.loadMarket(platform, submittedQuery) },
                )
            }

            skills.isEmpty() -> Text(
                "该市场暂无匹配技能",
                fontSize = 12.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 30.dp),
            )

            else -> Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                skills.forEach { skill ->
                    MarketSkillCard(
                        skill = skill,
                        installed = isInstalledLocally(skill, installedNames),
                        onClick = { detailSkill = skill },
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun MarketSkillCard(skill: MarketSkill, installed: Boolean, onClick: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(colors.card)
            .clickable(onClick = onClick)
            .padding(11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        MarketSkillIcon(url = skill.iconUrl, size = 40)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            // 第一行：标题（长标题单行省略）+ 已安装徽章
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    skill.displayName,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (installed) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "已安装",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.brand,
                    )
                }
            }
            // 第二行：描述摘要，最多两行截断
            if (skill.description.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    skill.description,
                    fontSize = 11.sp,
                    color = colors.textTertiary,
                    lineHeight = 15.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 第三行：安全徽章 + 版本 + 评分 + 下载量，统一元信息行
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SecurityBadge(skill.securityHint)
                Spacer(Modifier.width(6.dp))
                var hasMeta = false
                val meta = buildAnnotatedString {
                    if (skill.version.isNotBlank()) {
                        append(skill.version)
                        hasMeta = true
                    }
                    if (skill.rating > 0) {
                        if (hasMeta) append(" · ")
                        withStyle(SpanStyle(color = Color(0xFFC78A1E))) {
                            append("⭐ ")
                        }
                        append("%.1f".format(skill.rating / 10.0))
                        hasMeta = true
                    }
                    if (skill.downloads > 0) {
                        if (hasMeta) append(" · ")
                        append("${formatCount(skill.downloads)} 下载")
                        hasMeta = true
                    }
                }
                if (hasMeta) {
                    Text(
                        meta,
                        fontSize = 9.5.sp,
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun formatCount(n: Long): String = when {
    n >= 1000 -> String.format("%.1fk", n / 1000.0)
    else -> n.toString()
}

/**
 * 判断市场技能本地是否已安装。
 * 本地技能的 name 来自 SKILL.md frontmatter，市场侧最可靠的对应字段是 slug；
 * 同时把 displayName 作为兜底（部分平台 slug 与 name 不一致）。
 * 全部归一化后比对：小写 + 仅保留字母/数字，避免大小写、连字符、空格造成漏判。
 */
private fun isInstalledLocally(skill: MarketSkill, installedNames: Set<String>): Boolean {
    if (installedNames.isEmpty()) return false
    val norm: (String) -> String = { it.lowercase().filter { c -> c.isLetterOrDigit() } }
    val local = installedNames.map(norm).toSet()
    val candidates = listOf(skill.slug, skill.displayName, skill.id).map(norm).filter { it.isNotBlank() }
    return candidates.any { it in local }
}

/** 技能详情页：hero + 安全提示 + 元数据 + 安装；MIXED/SUSPICIOUS 弹二次确认。 */
@Composable
private fun SkillDetailView(
    skill: MarketSkill,
    detail: MarketSkillDetail?,
    loading: Boolean,
    installedNames: Set<String>,
    onBack: () -> Unit,
    vm: SettingsViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    onInstalled: (List<String>) -> Unit,
) {
    val colors = DsTheme.colors
    var showConfirm by remember { mutableStateOf(false) }
    var showOverwriteConfirm by remember { mutableStateOf(false) }
    var stageText by remember { mutableStateOf<String?>(null) }
    var resultText by remember { mutableStateOf<String?>(null) }
    var scanFindings by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmProcessing by remember { mutableStateOf(false) }

    val hint = detail?.securityHint ?: skill.securityHint
    val needsConfirm = SecurityGate.needsConfirmation(hint)
    val installed = isInstalledLocally(skill, installedNames)

    fun startInstall() {
        scope.launch {
            // 由 Adapter 重建下载引用（列表项的 installRef 可能未填）。
            val realRef = when (skill.provider) {
                MarketSource.SKILLHUB -> com.kitty.agent.agent.skill.market.SkillHubAdapter().buildInstallRef(skill)
                MarketSource.CLAWHUB -> com.kitty.agent.agent.skill.market.ClawHubAdapter().buildInstallRef(skill)
            }
            stageText = "解析中…"
            vm.marketInstaller().install(realRef, hint).collectLatest { stage ->
                stageText = when (stage) {
                    is InstallStage.Resolving -> "解析下载源…"
                    is InstallStage.Downloading -> "下载中… ${stage.percent}%"
                    is InstallStage.Extracting -> "解压中…"
                    is InstallStage.Scanning -> "安全扫描中…"
                    is InstallStage.Registering -> "注册技能中…"
                    is InstallStage.Done -> {
                        vm.notifySkillsChanged()
                        // 新装技能补进启用白名单，避免「装完默认关闭」。
                        onInstalled(stage.skillNames)
                        "安装完成：${stage.skillNames.joinToString()}"
                    }
                    is InstallStage.Failed -> "安装失败：${stage.reason}"
                }
            }
        }
    }

    // 真正开始安装：先走安全确认（如需），否则直接装
    fun requestInstall() {
        if (needsConfirm) {
            scope.launch {
                confirmProcessing = true
                val bytes = runCatching {
                    val ref = when (skill.provider) {
                        MarketSource.SKILLHUB -> com.kitty.agent.agent.skill.market.SkillHubAdapter().buildInstallRef(skill)
                        MarketSource.CLAWHUB -> com.kitty.agent.agent.skill.market.ClawHubAdapter().buildInstallRef(skill)
                    }
                    com.kitty.agent.agent.skill.market.MarketHttp.getBytes(ref.downloadUrl)
                }.getOrNull()
                scanFindings = bytes?.let { SecurityGate.scan(it).findings } ?: listOf("无法预下载扫描，安装时将再次扫描")
                confirmProcessing = false
                showConfirm = true
            }
        } else {
            startInstall()
        }
    }

    // 点击安装/更新：A —— 已存在则先弹覆盖确认
    fun onInstallClick() {
        if (installed) showOverwriteConfirm = true else requestInstall()
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsTopBar(title = "技能详情", onBack = onBack)

        // Hero
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.layer)
                .padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MarketSkillIcon(url = skill.iconUrl, size = 46)
            Spacer(Modifier.height(8.dp))
            Text(skill.displayName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Spacer(Modifier.height(5.dp))
            Text(
                "${skill.provider.label} · v${skill.version.ifBlank { "—" }}",
                fontSize = 11.sp,
                color = colors.textTertiary,
            )
        }

        if (loading) {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.brand)
            }
        }

        // 安全信号提示
        if (needsConfirm) {
            val warnBg = colors.warning.copy(alpha = 0.10f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(warnBg)
                    .padding(12.dp),
            ) {
                Text(
                    "⚠ 安全信号存在分歧，请谨慎",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.warning,
                )
                val reason = hint.details.joinToString().takeIf { it.isNotBlank() }
                    ?: "平台报告不一致，建议确认后再安装"
                Text(reason, fontSize = 11.sp, color = colors.textSecondary, modifier = Modifier.padding(top = 4.dp))
            }
        }

        SectionLabel("技能信息")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.layer)
                .padding(12.dp),
        ) {
            Kv("来源", skill.provider.label + (skill.ownerHandle?.let { " · @$it" } ?: ""))
            Kv("分类", skill.category ?: "—")
            Kv("下载", formatCount(skill.downloads))
            Kv("安装", formatCount(skill.installs))
            Kv("安全", SecurityGate.levelLabel(hint))
            if (skill.description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(skill.description, fontSize = 11.5.sp, color = colors.textSecondary, lineHeight = 17.sp)
            }
            detail?.changelog?.let { log ->
                if (log.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("更新说明：", fontSize = 10.5.sp, color = colors.textTertiary)
                    Text(log.take(400), fontSize = 11.sp, color = colors.textSecondary, lineHeight = 16.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.brand)
                .clickable { onInstallClick() }
                .padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (installed) "更新技能" else "安装技能",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
            )
        }
        if (installed) {
            Spacer(Modifier.height(8.dp))
            Text(
                "本地已安装同名技能，点击将覆盖更新",
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmProcessing) {
        MiuixWindowDialog(
            title = "安全确认",
            confirmText = "",
            onConfirm = {},
            hideConfirm = true,
            dismissText = null,
            onDismissRequest = {},
        ) { Text("正在下载并预扫描…", fontSize = 13.sp, color = colors.textSecondary) }
    }

    if (showConfirm) {
        MiuixWindowDialog(
            title = "安全确认",
            confirmText = "仍要安装",
            confirmDanger = true,
            onConfirm = { showConfirm = false; startInstall() },
            dismissText = "取消",
            onDismissRequest = { showConfirm = false },
        ) {
            Text(
                "该技能安全信号为「${SecurityGate.levelLabel(hint)}」，安装前请确认。",
                fontSize = 13.sp,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(colors.card)
                    .padding(10.dp),
            ) {
                Text("本地静态扫描（仅提示，不执行）：", fontSize = 11.sp, color = colors.textTertiary)
                if (scanFindings.isEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("✓ 未发现明显风险特征", fontSize = 11.5.sp, color = colors.success)
                } else {
                    scanFindings.forEach { f ->
                        Spacer(Modifier.height(3.dp))
                        Text("⚠ $f", fontSize = 11.5.sp, color = colors.warning)
                    }
                }
            }
        }
    }

    // A：装前覆盖确认——本地已存在同名技能时先拦截
    if (showOverwriteConfirm) {
        MiuixWindowDialog(
            title = "本地已安装",
            confirmText = "覆盖更新",
            confirmDanger = true,
            onConfirm = { showOverwriteConfirm = false; requestInstall() },
            dismissText = "取消",
            onDismissRequest = { showOverwriteConfirm = false },
        ) {
            Text(
                "本地已存在同名技能「${skill.displayName}」。继续将用市场版本覆盖本地文件（包括你做过的修改）。",
                fontSize = 13.sp,
                color = colors.textSecondary,
                lineHeight = 19.sp,
            )
        }
    }

    stageText?.let { text ->
        val done = text.startsWith("安装完成") || text.startsWith("安装失败")
        MiuixWindowDialog(
            title = if (done) "安装结果" else "安装进度",
            confirmText = "完成",
            onConfirm = {
                stageText = null
                if (text.startsWith("安装完成")) onBack()
            },
            hideConfirm = !done,
            dismissText = null,
            onDismissRequest = { if (done) stageText = null },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!done) CircularProgressIndicator(color = colors.brand, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(text, fontSize = 13.sp, color = if (text.startsWith("安装失败")) colors.danger else colors.textSecondary)
            }
        }
    }
}

@Composable
private fun Kv(label: String, value: String) {
    val colors = DsTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 11.sp, color = colors.textTertiary, modifier = Modifier.width(56.dp))
        Text(value, fontSize = 11.sp, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
