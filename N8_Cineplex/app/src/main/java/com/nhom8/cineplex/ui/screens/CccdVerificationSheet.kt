package com.nhom8.cineplex.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nhom8.cineplex.model.CccdPayload
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.ui.components.ActionButton
import com.nhom8.cineplex.ui.nfc.CitizenIdNfcActivity
import com.nhom8.cineplex.ui.theme.CineplexColors as C

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CccdVerificationSheet(vm: CineplexViewModel) {
    val context = LocalContext.current
    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val token = result.data?.getStringExtra(CitizenIdNfcActivity.EXTRA_VERIFICATION_TOKEN)
            val dob = result.data?.getStringExtra(CitizenIdNfcActivity.EXTRA_BIRTH_DATE_ISO)
            if (!token.isNullOrBlank() && !dob.isNullOrBlank()) {
                vm.submitAccountCccd(CccdPayload(token, dob))
            } else {
                vm.onAccountCccdFailed("Không nhận được kết quả xác thực CCCD. Vui lòng thử lại.")
            }
        } else {
            val msg = result.data?.getStringExtra(CitizenIdNfcActivity.EXTRA_ERROR)
            if (!msg.isNullOrBlank()) vm.onAccountCccdFailed(msg)
        }
    }
    ModalBottomSheet(onDismissRequest = vm::closeCccdVerifySheet, containerColor = C.Surface) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .testTag("cccd-verify-sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(color = Color(0xFFFEF2F2), shape = RoundedCornerShape(16.dp)) {
                Text("CCCD", Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = C.Error, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
            Text("Xác thực độ tuổi bằng CCCD gắn chip", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Tài khoản chưa xác thực CCCD chỉ đặt được phim nhãn P. Hãy quét chip CCCD một lần để máy chủ xác thực ngày sinh và mở khóa các phim K, T13, T16, T18 phù hợp độ tuổi.",
                color = C.Muted
            )
            Text(
                "Mỗi thẻ CCCD chỉ liên kết với một tài khoản duy nhất. Ảnh chụp thẻ chỉ xử lý trên máy để đọc MRZ và bị xóa ngay sau khi quét.",
                fontSize = 13.sp,
                color = C.Muted
            )
            if (vm.cccdVerifyError.isNotBlank()) {
                Text(vm.cccdVerifyError, color = C.Error, modifier = Modifier.testTag("cccd-verify-error"))
            }
            ActionButton(
                if (vm.cccdVerifying) "Đang xác thực trên máy chủ…" else "Xác thực CCCD & khuôn mặt",
                {
                    scanner.launch(
                        android.content.Intent(context, CitizenIdNfcActivity::class.java)
                            .putExtra(CitizenIdNfcActivity.EXTRA_PURPOSE, CitizenIdNfcActivity.PURPOSE_PROFILE_VERIFY)
                    )
                },
                Modifier.fillMaxWidth().testTag("cccd-sheet-scan-btn"),
                loading = vm.cccdVerifying
            )
            ActionButton("Để sau", vm::closeCccdVerifySheet, Modifier.fillMaxWidth(), secondary = true, loading = vm.cccdVerifying)
        }
    }
}
