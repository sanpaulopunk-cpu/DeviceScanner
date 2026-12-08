class PPCAdapter : ListAdapter<PPC, PPCAdapter.ViewHolder>(PPCDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPpcBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(currentList[position])
    }

    class ViewHolder(private val binding: ItemPpcBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(ppc: PPC) {
            binding.etPPCName.setText(ppc.name)
        }
    }
}

class PPCDiffCallback : DiffUtil.ItemCallback<PPC>() {
    override fun areItemsTheSame(oldItem: PPC, newItem: PPC): Boolean = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: PPC, newItem: PPC): Boolean = oldItem == newItem
}
