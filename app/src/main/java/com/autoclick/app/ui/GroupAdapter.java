package com.autoclick.app.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.autoclick.app.R;
import com.autoclick.app.model.ActionGroup;

import java.util.List;

/** 点位集合列表适配器：点整行直接运行，右侧按钮可编辑/删除。 */
public class GroupAdapter extends RecyclerView.Adapter<GroupAdapter.VH> {

    public interface Callback {
        void onRun(ActionGroup group);

        void onRename(ActionGroup group);

        void onDelete(ActionGroup group);
    }

    private final List<ActionGroup> groups;
    private final Callback callback;
    private String runningId;

    public GroupAdapter(List<ActionGroup> groups, Callback callback) {
        this.groups = groups;
        this.callback = callback;
    }

    public void setRunningId(String id) {
        runningId = id;
        notifyDataSetChanged();
    }

    public String getRunningId() {
        return runningId;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_group, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        ActionGroup g = groups.get(position);
        holder.title.setText(g.name);
        holder.detail.setText(g.summary());
        boolean running = g.id != null && g.id.equals(runningId);
        holder.badge.setText(running ? "运行中" : "运行");
        holder.badge.setTextColor(ContextCompat.getColor(holder.itemView.getContext(),
                running ? R.color.success : R.color.primary));
        holder.itemView.setOnClickListener(v -> {
            if (callback != null) callback.onRun(g);
        });
        holder.edit.setOnClickListener(v -> {
            if (callback != null) callback.onRename(g);
        });
        holder.delete.setOnClickListener(v -> {
            if (callback != null) callback.onDelete(g);
        });
    }

    @Override
    public int getItemCount() {
        return groups == null ? 0 : groups.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView detail;
        final TextView badge;
        final ImageButton edit;
        final ImageButton delete;

        VH(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.group_title);
            detail = itemView.findViewById(R.id.group_detail);
            badge = itemView.findViewById(R.id.group_badge);
            edit = itemView.findViewById(R.id.group_edit);
            delete = itemView.findViewById(R.id.group_delete);
        }
    }
}
