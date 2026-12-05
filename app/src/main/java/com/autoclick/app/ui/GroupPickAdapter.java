package com.autoclick.app.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.autoclick.app.R;
import com.autoclick.app.model.ClickAction;
import com.google.android.material.checkbox.MaterialCheckBox;

import java.util.List;

/** 打包集合时用的勾选列表适配器。 */
public class GroupPickAdapter extends RecyclerView.Adapter<GroupPickAdapter.VH> {

    private final List<ClickAction> actions;
    private final boolean[] checked;

    public GroupPickAdapter(List<ClickAction> actions, boolean[] checked) {
        this.actions = actions;
        this.checked = checked;
    }

    public int selectedCount() {
        int n = 0;
        for (boolean b : checked) if (b) n++;
        return n;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_group_pick, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        ClickAction a = actions.get(position);
        holder.title.setText((position + 1) + ". " + ClickAction.typeName(a.type) + " · " + a.title());
        holder.detail.setText(a.summary());
        holder.check.setOnCheckedChangeListener(null);
        holder.check.setChecked(position < checked.length && checked[position]);
        holder.itemView.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= checked.length) return;
            checked[pos] = !checked[pos];
            holder.check.setChecked(checked[pos]);
        });
        holder.check.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= checked.length) return;
            checked[pos] = holder.check.isChecked();
        });
    }

    @Override
    public int getItemCount() {
        return actions == null ? 0 : actions.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final MaterialCheckBox check;
        final TextView title;
        final TextView detail;

        VH(@NonNull View itemView) {
            super(itemView);
            check = itemView.findViewById(R.id.pick_check);
            title = itemView.findViewById(R.id.pick_title);
            detail = itemView.findViewById(R.id.pick_detail);
        }
    }
}
