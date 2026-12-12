package ru.bothub.fire.ui.charts

/**
 * Индикаторы, которые считаются локально из уже загруженных свечей:
 * сервер для них не нужен, поэтому они работают и в офлайне.
 */
object Indicators {

    /**
     * Простая скользящая средняя (SMA) по [values] с периодом [period].
     *
     * Результат выровнен по входному списку: элемент `i` — среднее
     * `values[i - period + 1 .. i]`, а первые `period - 1` элементов — null
     * (данных для среднего ещё недостаточно, рисовать нечего).
     */
    fun movingAverage(values: List<Double>, period: Int): List<Double?> {
        if (period <= 0) return List(values.size) { null }
        if (values.isEmpty()) return emptyList()
        val result = MutableList<Double?>(values.size) { null }
        var sum = 0.0
        for (index in values.indices) {
            sum += values[index]
            if (index >= period) {
                sum -= values[index - period]
            }
            if (index >= period - 1) {
                result[index] = sum / period
            }
        }
        return result
    }
}
