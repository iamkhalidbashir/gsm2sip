package com.callagent.gateway

internal object DeviceProfileSelector {
    fun select(
        hardware: String,
        board: String,
        model: String,
        multiMedia9CaptureEndpoint: PcmEndpoint?,
    ): DeviceProfile =
        when {
            multiMedia9CaptureEndpoint != null -> QualcommMultiMedia9Profile.create(multiMedia9CaptureEndpoint)
            board.contains("msm8930") || hardware.contains("qcom") && model.contains("gt-i919") ->
                DeviceProfile.msm8930()
            board.contains("exynos9820") || hardware.contains("exynos") && model.contains("sm-g970") ->
                DeviceProfile.exynos9820()
            hardware.contains("qcom") || hardware.contains("qualcomm") ->
                DeviceProfile.genericQualcomm()
            hardware.contains("exynos") || hardware.contains("samsung") ->
                DeviceProfile.genericExynos()
            else -> DeviceProfile.generic()
        }
}
