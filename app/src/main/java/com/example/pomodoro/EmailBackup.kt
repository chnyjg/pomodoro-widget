package com.example.pomodoro

import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLSocketFactory

/**
 * 邮箱自动备份：
 * - 每天首次打开 App：先通过 IMAP 拉取邮箱里最新一封备份邮件，把手机里缺失的记录补回来；
 *   再把当前完整备份通过 SMTP 作为附件发回自己的邮箱（每天只发一封）。
 * - 不依赖第三方库：直接手写 SMTP(SSL 465) / IMAP(SSL 993) 协议，只支持自己发出的固定格式邮件。
 * - 所有网络操作都在调用方的后台线程里执行（本类不创建线程）。
 */
object EmailBackup {

    private const val SMTP_PORT = 465
    private const val IMAP_PORT = 993
    private const val BOUNDARY = "----PomodoroBackupBoundary7MA4YWxkTrZu0gW"
    private const val SUBJECT_PREFIX = "Pomodoro BackUp"
    private const val MAX_SCAN = 10
    private const val READ_TIMEOUT_MS = 20000

    data class Result(val ok: Boolean, val message: String, val merged: Boolean = false)

    @Volatile
    private var running = false

    /** 只保留字母数字：防住粘贴时带上的中文说明、空格、换行、零宽字符 */
    fun cleanAuth(raw: String): String =
        raw.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

    fun cleanEmail(raw: String): String =
        raw.filter { it.code in 33..126 && it != '<' && it != '>' }

    fun isConfigured(prefs: SharedPreferences): Boolean =
        cleanEmail(prefs.getString("backupEmail", "") ?: "").isNotEmpty() &&
            cleanAuth(prefs.getString("backupAuth", "") ?: "").isNotEmpty()

    /**
     * 同步一次：先补回本地缺失，再（每天一封或 forceSend）发送最新备份到邮箱。
     * 返回给界面提示用的结果；网络异常不抛出。
     */
    fun sync(prefs: SharedPreferences, forceSend: Boolean): Result {
        if (running) return Result(false, "备份正在进行中")
        val email = cleanEmail(prefs.getString("backupEmail", "") ?: "")
        val auth = cleanAuth(prefs.getString("backupAuth", "") ?: "")
        if (email.isEmpty() || auth.isEmpty()) return Result(false, "请先填写邮箱地址和授权码")
        if (email.lowercase(Locale.US).endsWith("@qq.com") && auth.length != 16) {
            return Result(false, "授权码位数不对：QQ 邮箱授权码是 16 位字母，当前识别到 ${auth.length} 位，请重新复制授权码")
        }
        running = true
        return try {
            val today = TimerService.todayStr()
            // 1) 拉取邮箱里最新备份，补回本地缺失（重装/清数据后靠这一步自动恢复）
            var imapErr: String? = null
            val remoteJson = try {
                imapFetchLatestBackup(email, auth)
            } catch (e: Exception) {
                imapErr = e.message ?: e.javaClass.simpleName
                null
            }
            val merge = if (remoteJson != null) BackupHelper.mergeMissing(prefs, remoteJson) else null
            // 2) 每天发一封（或手动点「立即备份」强制发）
            var sent = false
            if (forceSend || prefs.getString("backupLastDate", "") != today) {
                val json = BackupHelper.export(prefs)
                val now = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                smtpSend(
                    email, auth, email,
                    "$SUBJECT_PREFIX $today",
                    "番茄钟自动备份 $today $now\n\n备份文件见附件（JSON）。\n重装 App 后填好邮箱和授权码，打开 App 会自动从邮箱补回缺失的记录。",
                    "pomodoro_backup_${today.replace("-", "")}.json",
                    json
                )
                prefs.edit()
                    .putString("backupLastDate", today)
                    .putString("backupLastTime", now)
                    .apply()
                sent = true
            }
            val parts = ArrayList<String>()
            if (sent) parts.add("已备份到邮箱")
            if (merge != null && merge.changed) parts.add(merge.summary)
            if (imapErr != null) parts.add("读取邮箱旧备份失败：$imapErr")
            if (parts.isEmpty()) parts.add("今天的备份已发送过")
            Result(true, parts.joinToString("；"), merged = merge?.changed == true)
        } catch (e: Exception) {
            Result(false, "邮箱备份失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            running = false
        }
    }

    // ---------- 邮箱服务器地址（按域名自动匹配） ----------

    private fun smtpHostOf(email: String): String {
        val domain = email.substringAfter("@", "").lowercase(Locale.US)
        return when (domain) {
            "qq.com", "foxmail.com", "vip.qq.com" -> "smtp.qq.com"
            "163.com" -> "smtp.163.com"
            "126.com" -> "smtp.126.com"
            "gmail.com" -> "smtp.gmail.com"
            "outlook.com", "hotmail.com", "live.com" -> "smtp-mail.outlook.com"
            else -> "smtp.$domain"
        }
    }

    private fun imapHostOf(email: String): String {
        val domain = email.substringAfter("@", "").lowercase(Locale.US)
        return when (domain) {
            "qq.com", "foxmail.com", "vip.qq.com" -> "imap.qq.com"
            "163.com" -> "imap.163.com"
            "126.com" -> "imap.126.com"
            "gmail.com" -> "imap.gmail.com"
            "outlook.com", "hotmail.com", "live.com" -> "outlook.office365.com"
            else -> "imap.$domain"
        }
    }

    // ---------- SMTP 发送 ----------

    private fun smtpSend(user: String, pass: String, to: String, subject: String, body: String, attName: String, attJson: String) {
        val host = smtpHostOf(user)
        (SSLSocketFactory.getDefault().createSocket(host, SMTP_PORT) as Socket).use { s ->
            s.soTimeout = READ_TIMEOUT_MS
            val input = s.getInputStream().buffered()
            val out = s.getOutputStream()
            expectLine(input, "220")
            sendCmd(out, "EHLO pomodoro")
            readMulti(input, "250")
            sendCmd(out, "AUTH LOGIN")
            expectLine(input, "334")
            sendCmd(out, b64(user))
            expectLine(input, "334")
            sendCmd(out, b64(pass))
            val authResp = readLine(input) ?: throw IOException("连接被关闭")
            if (!authResp.startsWith("235")) throw IOException(authError(authResp))
            sendCmd(out, "MAIL FROM:<$user>")
            expectLine(input, "250")
            sendCmd(out, "RCPT TO:<$to>")
            expectLine(input, "250")
            sendCmd(out, "DATA")
            expectLine(input, "354")
            out.write(buildMime(user, to, subject, body, attName, attJson).toByteArray(Charsets.UTF_8))
            out.write("\r\n.\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
            expectLine(input, "250")
            try { sendCmd(out, "QUIT") } catch (_: Exception) { }
        }
    }

    private fun buildMime(from: String, to: String, subject: String, body: String, attName: String, attJson: String): String {
        val bodyB64 = b64(body)
        val attB64 = wrap76(b64(attJson))
        val sb = StringBuilder()
        sb.append("From: <").append(from).append(">\r\n")
        sb.append("To: <").append(to).append("\r\n")
        sb.append("Subject: ").append(subject).append("\r\n")
        sb.append("Date: ").append(SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())).append("\r\n")
        sb.append("MIME-Version: 1.0\r\n")
        sb.append("Content-Type: multipart/mixed; boundary=\"").append(BOUNDARY).append("\"\r\n\r\n")
        sb.append("--").append(BOUNDARY).append("\r\n")
        sb.append("Content-Type: text/plain; charset=UTF-8\r\n")
        sb.append("Content-Transfer-Encoding: base64\r\n\r\n")
        sb.append(bodyB64).append("\r\n")
        sb.append("--").append(BOUNDARY).append("\r\n")
        sb.append("Content-Type: application/json; name=\"").append(attName).append("\"\r\n")
        sb.append("Content-Transfer-Encoding: base64\r\n")
        sb.append("Content-Disposition: attachment; filename=\"").append(attName).append("\"\r\n\r\n")
        sb.append(attB64).append("\r\n")
        sb.append("--").append(BOUNDARY).append("--\r\n")
        return sb.toString()
    }

    private fun sendCmd(out: OutputStream, cmd: String) {
        out.write((cmd + "\r\n").toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun expectLine(input: InputStream, code: String) {
        val line = readLine(input) ?: throw IOException("连接被关闭")
        if (!line.startsWith(code)) throw IOException("服务器返回异常：$line")
    }

    private fun readMulti(input: InputStream, code: String) {
        while (true) {
            val line = readLine(input) ?: throw IOException("连接被关闭")
            if (line.startsWith("$code ")) return
            if (!line.startsWith("$code-") && !line.startsWith(code)) throw IOException("服务器返回异常：$line")
        }
    }

    // ---------- IMAP 读取最新备份 ----------

    private fun imapFetchLatestBackup(user: String, pass: String): String? {
        val host = imapHostOf(user)
        (SSLSocketFactory.getDefault().createSocket(host, IMAP_PORT) as Socket).use { s ->
            s.soTimeout = READ_TIMEOUT_MS
            val input = s.getInputStream().buffered()
            val out = s.getOutputStream()
            readLine(input)   // 服务端问候语
            sendCmd(out, "A1 LOGIN \"$user\" \"$pass\"")
            val loginResp = readUntilTag(input, "A1") ?: throw IOException("连接被关闭")
            if (loginResp.startsWith("A1 NO")) throw IOException(authError(loginResp))
            sendCmd(out, "A2 EXAMINE INBOX")
            readUntilTag(input, "A2")
            sendCmd(out, "A3 UID SEARCH ALL")
            var uidsLine = ""
            while (true) {
                val line = readLine(input) ?: break
                if (line.startsWith("* SEARCH")) uidsLine = line.removePrefix("* SEARCH").trim()
                if (line.startsWith("A3 ")) break
            }
            val uids = uidsLine.split(" ").filter { it.isNotBlank() }
            if (uids.isEmpty()) return null
            // 从最新（UID 最大）往前逐封检查，只取主题匹配的备份邮件
            var tagNo = 4
            for (uid in uids.reversed().take(MAX_SCAN)) {
                val tag = "A${tagNo++}"
                sendCmd(out, "$tag UID FETCH $uid (BODY.PEEK[HEADER.FIELDS (SUBJECT)])")
                val header = fetchLiteral(input, tag)
                if (header == null || !header.contains(SUBJECT_PREFIX)) continue
                val tag2 = "A${tagNo++}"
                sendCmd(out, "$tag2 UID FETCH $uid BODY.PEEK[]")
                val raw = fetchLiteral(input, tag2) ?: continue
                val json = extractAttachmentJson(raw) ?: continue
                if (jsonValid(json)) {
                    try { sendCmd(out, "A9 LOGOUT") } catch (_: Exception) { }
                    return json
                }
            }
            try { sendCmd(out, "A9 LOGOUT") } catch (_: Exception) { }
            return null
        }
    }

    /** 登录被拒时的友好提示（535 表示邮箱或授权码不对） */
    private fun authError(serverLine: String): String =
        if (serverLine.contains("535")) "邮箱地址或授权码不正确（$serverLine）" else "服务器返回异常：$serverLine"

    private fun readUntilTag(input: InputStream, tag: String): String? {
        while (true) {
            val line = readLine(input) ?: return null
            if (line.startsWith("$tag ")) return line
        }
    }

    /** 读一条 FETCH 响应里的 literal 数据（{n} 后紧跟 n 字节），并读到该命令的结尾 */
    private fun fetchLiteral(input: InputStream, tag: String): String? {
        var literal: ByteArray? = null
        while (true) {
            val line = readLine(input) ?: break
            if (line.startsWith("$tag ")) break
            val n = trailingLiteralSize(line)
            if (n > 0) {
                val buf = ByteArray(n)
                var off = 0
                while (off < n) {
                    val k = input.read(buf, off, n - off)
                    if (k < 0) break
                    off += k
                }
                literal = buf
            }
        }
        return literal?.let { String(it, Charsets.UTF_8) }
    }

    /** 行尾形如 "{123}" 时返回 123，否则 -1（纯手写解析，不用正则，避开部分机型正则兼容问题） */
    private fun trailingLiteralSize(line: String): Int {
        if (!line.endsWith("}")) return -1
        val open = line.lastIndexOf('{')
        if (open < 0 || open >= line.length - 2) return -1
        return line.substring(open + 1, line.length - 1).toIntOrNull() ?: -1
    }

    /** 从原始邮件中取出 application/json 附件并 base64 解码 */
    private fun extractAttachmentJson(raw: String): String? {
        // 统一成 \n 换行（不同邮箱服务器可能把 CRLF 存成 LF）
        val mail = raw.replace("\r\n", "\n")
        val idx = mail.indexOf("Content-Type: application/json")
        if (idx < 0) return null
        val hdrEnd = mail.indexOf("\n\n", idx)
        if (hdrEnd < 0) return null
        val nextBoundary = mail.indexOf("--$BOUNDARY", hdrEnd)
        val part = mail.substring(hdrEnd + 2, if (nextBoundary < 0) mail.length else nextBoundary)
        val b64 = part.filterNot { it.isWhitespace() }
        return try {
            String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun jsonValid(json: String): Boolean = try {
        JSONObject(json).optString("app") == "pomodoro-widget"
    } catch (_: Exception) {
        false
    }

    // ---------- 小工具 ----------

    private fun b64(s: String): String = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    /** 每 76 个字符折行（MIME base64 规范） */
    private fun wrap76(s: String): String {
        if (s.length <= 76) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val end = minOf(i + 76, s.length)
            sb.append(s, i, end)
            if (end < s.length) sb.append("\r\n")
            i = end
        }
        return sb.toString()
    }

    /** 从流里逐字节读一行（\r\n 或 \n 结尾），返回不含换行符的字符串；EOF 返回 null */
    private fun readLine(input: InputStream): String? {
        val bos = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (bos.size() == 0) null else String(bos.toByteArray(), Charsets.UTF_8)
            if (c == '\n'.code) break
            if (c != '\r'.code) bos.write(c)
        }
        return String(bos.toByteArray(), Charsets.UTF_8)
    }
}
