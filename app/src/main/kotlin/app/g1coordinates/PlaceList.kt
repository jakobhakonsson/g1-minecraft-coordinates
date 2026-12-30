package app.g1coordinates

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.g1coordinates.databinding.ItemPlaceBinding

/** [numbers] is empty without 0,0. */
data class Row(val id: String, val name: String, val numbers: String, val selected: Boolean)

class PlaceList(private val onTap: (Row) -> Unit, private val onMore: (Row, View) -> Unit) :
    ListAdapter<Row, PlaceList.Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.id == b.id
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }) {
    class Holder(val view: ItemPlaceBinding) : RecyclerView.ViewHolder(view.root)

    override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
        Holder(ItemPlaceBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        val start = row.id == Chart.START
        with(holder.view) {
            name.text = row.name
            numbers.text = row.numbers
            mark.setImageResource(if (row.selected) R.drawable.ic_check else if (start) R.drawable.ic_origin else R.drawable.ic_place)
            root.isSelected = row.selected
            root.contentDescription = "${row.name}, ${row.numbers}${if (row.selected) ", shown on the glasses" else ""}"
            root.setOnClickListener { onTap(row) }
            // Keeps its room, so that the numbers line up.
            more.visibility = if (start) View.INVISIBLE else View.VISIBLE
            more.contentDescription = "More for ${row.name}"
            more.setOnClickListener { onMore(row, it) }
        }
    }
}
