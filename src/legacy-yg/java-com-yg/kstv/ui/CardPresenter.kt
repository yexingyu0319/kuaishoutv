package com.yg.kstv.ui

import android.view.ViewGroup
import androidx.leanback.widget.ImageCardView
import androidx.leanback.widget.Presenter
import coil.load
import com.yg.kstv.R
import com.yg.kstv.model.Drama

class CardPresenter : Presenter() {

    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val card = ImageCardView(parent.context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setMainImageDimensions(313, 176)
            setInfoAreaBackgroundColor(0xFF1A1A1A.toInt())
        }
        return ViewHolder(card)
    }

    override fun onBindViewHolder(viewHolder: ViewHolder, item: Any) {
        val drama = item as Drama
        val card = viewHolder.view as ImageCardView
        card.titleText = drama.title
        card.contentText = drama.desc.ifBlank { drama.author }
        card.mainImageView.load(drama.cover.ifBlank { null }) {
            crossfade(true)
            placeholder(R.drawable.card_placeholder)
            error(R.drawable.card_placeholder)
        }
    }

    override fun onUnbindViewHolder(viewHolder: ViewHolder) {
        (viewHolder.view as ImageCardView).mainImageView.setImageDrawable(null)
    }
}