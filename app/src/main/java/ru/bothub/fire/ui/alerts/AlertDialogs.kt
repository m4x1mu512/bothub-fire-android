package ru.bothub.fire.ui.alerts

import android.content.Context
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import ru.bothub.fire.R
import ru.bothub.fire.data.model.AlertCondition
import ru.bothub.fire.data.model.PriceAlert
import ru.bothub.fire.databinding.DialogAddAlertBinding

/**
 * Диалог создания ценового оповещения.
 *
 * Один и тот же диалог используется из ленты (длинное нажатие на котировку),
 * из экрана графиков и из списка оповещений.
 */
object AlertDialogs {

    private val CONDITIONS = listOf(
        AlertCondition.ABOVE to R.string.alert_above,
        AlertCondition.BELOW to R.string.alert_below,
        AlertCondition.CHANGE_UP to R.string.alert_change_up,
        AlertCondition.CHANGE_DOWN to R.string.alert_change_down
    )

    fun show(
        context: Context,
        symbolKey: String,
        symbolName: String,
        currentPrice: Double?,
        onSaved: (PriceAlert) -> Unit
    ) {
        val binding = DialogAddAlertBinding.inflate(LayoutInflater.from(context))
        binding.dialogSymbol.text = symbolName.ifBlank { symbolKey }
        if (currentPrice != null && currentPrice > 0) {
            binding.dialogLevel.setText(trim(currentPrice))
            binding.dialogPrice.text =
                context.getString(R.string.alert_current_price, trim(currentPrice))
        }

        val labels = CONDITIONS.map { context.getString(it.second) }
        binding.dialogCondition.setAdapter(
            ArrayAdapter(context, android.R.layout.simple_list_item_1, labels)
        )
        binding.dialogCondition.setText(labels.first(), false)

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.alert_dialog_title)
            .setView(binding.root)
            .setNegativeButton(R.string.alert_cancel, null)
            .setPositiveButton(R.string.alert_save, null)
        val dialog = builder.show()

        // Кнопку «Сохранить» обрабатываем сами: так диалог не закрывается,
        // если уровень введён некорректно.
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val condition = CONDITIONS.firstOrNull {
                context.getString(it.second) == binding.dialogCondition.text?.toString()
            }?.first ?: AlertCondition.ABOVE

            val level = binding.dialogLevel.text?.toString()
                ?.replace(',', '.')
                ?.trim()
                ?.toDoubleOrNull()

            if (level == null || level <= 0.0) {
                binding.dialogLevel.error = context.getString(R.string.alert_level)
                return@setOnClickListener
            }

            val changePct = when (condition) {
                AlertCondition.CHANGE_UP, AlertCondition.CHANGE_DOWN -> level
                else -> null
            }
            val target = when (condition) {
                AlertCondition.CHANGE_UP, AlertCondition.CHANGE_DOWN -> 0.0
                else -> level
            }

            onSaved(
                PriceAlert(
                    id = java.util.UUID.randomUUID().toString(),
                    symbolKey = symbolKey,
                    symbolName = symbolName.ifBlank { symbolKey },
                    condition = condition,
                    targetPrice = target,
                    changePct = changePct,
                    enabled = true,
                    repeat = binding.dialogRepeat.isChecked,
                    note = binding.dialogNote.text?.toString()?.trim()?.ifBlank { null },
                    createdAt = System.currentTimeMillis(),
                    lastTriggeredAt = null
                )
            )
            dialog.dismiss()
        }
    }

    private fun trim(value: Double): String =
        if (value >= 1000) String.format(java.util.Locale.US, "%.2f", value)
        else String.format(java.util.Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
}
