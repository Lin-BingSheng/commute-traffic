package com.example.commutetraffic

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.commutetraffic.data.RouteStore
import com.example.commutetraffic.databinding.ActivityRouteEditBinding
import com.example.commutetraffic.model.DIR_HOME
import com.example.commutetraffic.model.DIR_WORK
import com.example.commutetraffic.model.Route
import com.example.commutetraffic.net.AmapClient

class RouteEditActivity : AppCompatActivity() {
    private lateinit var binding: ActivityRouteEditBinding
    private var editingId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val direction = intent.getIntExtra("direction", DIR_WORK)
        editingId = intent.getStringExtra("route_id")
        binding.rgDir.check(if (direction == DIR_WORK) R.id.rbWork else R.id.rbHome)

        if (editingId != null) {
            val r = RouteStore.load(this).firstOrNull { it.id == editingId }
            r?.let {
                binding.etName.setText(it.name)
                binding.etOrigin.setText(it.originText)
                binding.etDest.setText(it.destText)
                binding.etWp.setText(it.waypointsText)
            }
        }

        binding.btnSave.setOnClickListener { save() }
    }

    private fun save() {
        val name = binding.etName.text.toString().trim()
        val origin = binding.etOrigin.text.toString().trim()
        val dest = binding.etDest.text.toString().trim()
        val wp = binding.etWp.text.toString().trim()
        val dir = if (binding.rgDir.checkedRadioButtonId == R.id.rbWork) DIR_WORK else DIR_HOME

        if (name.isEmpty() || origin.isEmpty() || dest.isEmpty()) {
            Toast.makeText(this, "名称、起点、终点都要填", Toast.LENGTH_SHORT).show()
            return
        }

        val id = editingId ?: RouteStore.nextId()
        val route = Route(id, name, dir, origin, dest, waypointsText = wp)

        // 后台地理编码，把地址变成坐标缓存起来。geocode 返回 null（未配 Key / 请求失败 / 无匹配）
        // 时该字段留空，路线仍会保存 —— 但真正的问题不是"失败"：v3/geocode/geo 对「中关村」
        // 「建国路88号」这类输入会返回 status=1 却解析到外省市，只加失败提示救不了。
        // TODO(待办)：地址录入将改为 v3/place/text POI 搜索 + 下拉选择（设计定稿后另派），
        //            本段逻辑届时整体替换，现在不再投入改造。
        Thread {
            val oc = AmapClient.geocode(this, origin) ?: ""
            val dc = AmapClient.geocode(this, dest) ?: ""
            val wc = if (wp.isNotBlank())
                wp.split(";").mapNotNull { AmapClient.geocode(this, it.trim()) }.joinToString(";")
            else ""
            val finalRoute = route.copy(originCoord = oc, destCoord = dc, waypointsCoord = wc)
            runOnUiThread {
                if (editingId != null) RouteStore.update(this, finalRoute)
                else RouteStore.add(this, finalRoute)
                finish()
            }
        }.start()
    }
}
