package com.autoclick.app.ui;

import android.graphics.Color;
import android.graphics.PorterDuff;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.autoclick.app.R;
import com.autoclick.app.model.ClickAction;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.List;
import java.util.Locale;

/** 点位列表适配器。 */
public class ActionAdapter extends RecyclerView.Adapter<ActionAdapter.VH> {

    public interface Callback {
        void onEdit(ClickAction action, int position);

        void onDelete(ClickAction action, int position);

        void onToggle(ClickAction action, int position, boolean enabled);

        void onReorderRequested();
    }

    private final List<ClickAction> actions;
    private final Callback callback;

    public ActionAdapter(List<ClickAction> actions, Callback callback) {
        this.actions = actions;
        this.callback = callback;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_action, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        ClickAction a = actions.get(position);
        holder.index.setText(String.format(Locale.CHINA, "%d", position + 1));
        holder.title.setText(a.type == ClickAction.TYPE_WAIT
                ? a.title()
                : ClickAction.typeName(a.type) + " · " + a.title());
        holder.detail.setText(a.summary());
        int color = ContextCompat.getColor(holder.itemView.getContext(),
                a.enabled ? R.color.text_primary : R.color.text_hint);
        holder.title.setTextColor(color);
        holder.index.setAlpha(a.enabled ? 1f : 0.45f);
        holder.itemView.setAlpha(a.enabled ? 1f : 0.6f);
        holder.toggle.setOnCheckedChangeListener(null);
        holder.toggle.setChecked(a.enabled);
        holder.toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            a.enabled = isChecked;
            final int pos = holder.getAdapterPosition();
            if (callback != null && pos != RecyclerView.NO_POSITION) callback.onToggle(a, pos, isChecked);
            // 不能在 RecyclerView 布局计算期间刷新，延后一帧
            holder.itemView.post(() -> {
                int current = holder.getAdapterPosition();
                if (current != RecyclerView.NO_POSITION) notifyItemChanged(current);
            });
        });
        holder.edit.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (callback != null && pos != RecyclerView.NO_POSITION) callback.onEdit(a, pos);
        });
        holder.delete.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (callback != null && pos != RecyclerView.NO_POSITION) callback.onDelete(a, pos);
        });
    }

    @Override
    public int getItemCount() {
        return actions == null ? 0 : actions.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView index;
        final TextView title;
        final TextView detail;
        final ImageButton edit;
        final ImageButton delete;
        final MaterialSwitch toggle;

        VH(@NonNull View itemView) {
            super(itemView);
            index = itemView.findViewById(R.id.item_index);
            title = itemView.findViewById(R.id.item_title);
            detail = itemView.findViewById(R.id.item_detail);
            edit = itemView.findViewById(R.id.item_edit);
            delete = itemView.findViewById(R.id.item_delete);
            toggle = itemView.findViewById(R.id.item_switch);
        }
    }
}
