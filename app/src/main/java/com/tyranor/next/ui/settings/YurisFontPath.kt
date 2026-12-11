package com.tyranor.next.ui.settings

import android.content.Context
import android.net.Uri
import com.tyranor.next.core.engine.runtime.RuntimeModuleSettingPathResolver

/**
 * YU-RIS 字体路径解析（全局与单游戏共用）：保存选择来源在共享存储上的原始本地路径，
 * 不复制到主 App 私有目录，宿主自己读取并管理副本。
 *
 * 复用 runtime 模块的 SAF 解析（Documents 根 / 最近、provider 超时、Android/data|obb
 * 拒绝），解析结果还需是普通文件；不校验字体格式，读取与格式判断由宿主负责。
 * 失败返回 null，由页面提示改选本地文件。
 */
internal suspend fun resolveYurisFontPath(context: Context, uri: Uri): String? =
    RuntimeModuleSettingPathResolver.resolveLocalPath(context, uri.toString())
        ?.takeIf { java.io.File(it).isFile }
