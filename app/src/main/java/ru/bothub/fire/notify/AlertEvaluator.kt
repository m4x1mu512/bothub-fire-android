package ru.bothub.fire.notify

import ru.bothub.fire.data.model.AlertCondition
import ru.bothub.fire.data.model.PriceAlert
import ru.bothub.fire.data.model.Quote

/**
 * Проверка условий оповещений против текущих котировок.
 *
 * Условия:
 *  - [AlertCondition.ABOVE] — цена выше заданного уровня;
 *  - [AlertCondition.BELOW] — цена ниже заданного уровня;
 *  - [AlertCondition.CHANGE_UP] — изменение за сутки выше порога, в процентах;
 *  - [AlertCondition.CHANGE_DOWN] — изменение за сутки ниже −порога, в процентах.
 *
 * Чтобы одно условие не «стреляло» на каждом тике, у оповещения есть
 * [PriceAlert.lastTriggeredAt] и пауза [COOLDOWN_MS]; одноразовые (repeat = false)
 * после срабатывания выключаются.
 */
object AlertEvaluator {

    const val COOLDOWN_MS = 10 * 60 * 1000L

    data class Trigger(val alert: PriceAlert, val quote: Quote)

    fun evaluate(
        alerts: List<PriceAlert>,
        quotes: List<Quote>,
        now: Long = System.currentTimeMillis()
    ): List<Trigger> {
        if (alerts.isEmpty() || quotes.isEmpty()) return emptyList()
        val byKey = quotes.associateBy { it.key }
        val out = ArrayList<Trigger>()
        alerts.forEach { alert ->
            if (!alert.enabled) return@forEach
            val quote = byKey[alert.symbolKey] ?: return@forEach
            if (!isTriggered(alert, quote, now)) return@forEach
            out += Trigger(alert, quote)
        }
        return out
    }

    private fun isTriggered(alert: PriceAlert, quote: Quote, now: Long): Boolean {
        val last = alert.lastTriggeredAt
        if (last != null) {
            if (!alert.repeat) return false
            if (now - last < COOLDOWN_MS) return false
        }
        return when (alert.condition) {
            AlertCondition.ABOVE -> quote.price >= alert.targetPrice
            AlertCondition.BELOW -> quote.price <= alert.targetPrice
            AlertCondition.CHANGE_UP -> {
                val change = quote.changePct ?: return false
                change >= (alert.changePct ?: alert.targetPrice)
            }
            AlertCondition.CHANGE_DOWN -> {
                val change = quote.changePct ?: return false
                change <= -(alert.changePct ?: alert.targetPrice)
            }
        }
    }
}
