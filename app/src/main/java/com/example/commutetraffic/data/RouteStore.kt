package com.example.commutetraffic.data

import android.content.Context
import com.example.commutetraffic.model.Route
import org.json.JSONArray
import org.json.JSONObject

object RouteStore {
    private const val NAME = "routes"
    private const val KEY = "route_list"

    fun load(ctx: Context): MutableList<Route> {
        val raw = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(KEY, null) ?: return mutableListOf()
        val list = mutableListOf<Route>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    Route(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        direction = o.getInt("direction"),
                        originText = o.getString("originText"),
                        destText = o.getString("destText"),
                        originCoord = o.optString("originCoord", ""),
                        destCoord = o.optString("destCoord", ""),
                        waypointsText = o.optString("waypointsText", ""),
                        waypointsCoord = o.optString("waypointsCoord", "")
                    )
                )
            }
        } catch (_: Exception) {
            // 解析失败就当空列表，不崩
        }
        return list
    }

    fun save(ctx: Context, routes: List<Route>) {
        val arr = JSONArray()
        for (r in routes) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("direction", r.direction)
                    put("originText", r.originText)
                    put("destText", r.destText)
                    put("originCoord", r.originCoord)
                    put("destCoord", r.destCoord)
                    put("waypointsText", r.waypointsText)
                    put("waypointsCoord", r.waypointsCoord)
                }
            )
        }
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun add(ctx: Context, route: Route) {
        val list = load(ctx)
        list.add(route)
        save(ctx, list)
    }

    fun update(ctx: Context, route: Route) {
        val list = load(ctx)
        val idx = list.indexOfFirst { it.id == route.id }
        if (idx >= 0) list[idx] = route else list.add(route)
        save(ctx, list)
    }

    fun remove(ctx: Context, id: String) {
        save(ctx, load(ctx).filter { it.id != id })
    }

    fun nextId(): String = "r_" + System.currentTimeMillis().toString()
}
