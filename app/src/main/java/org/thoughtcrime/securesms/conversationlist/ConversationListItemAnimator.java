package org.thoughtcrime.securesms.conversationlist;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

public class ConversationListItemAnimator extends DefaultItemAnimator {

  private static final long ANIMATION_DURATION = 200;

  private int pendingChangeMoves;

  public ConversationListItemAnimator() {
    setMoveDuration(0);
    setAddDuration(0);
    setChangeDuration(ANIMATION_DURATION);
  }

  @Override
  public boolean animateChange(@NonNull RecyclerView.ViewHolder oldHolder, @NonNull RecyclerView.ViewHolder newHolder, int fromX, int fromY, int toX, int toY) {
    if (fromX != toX || fromY != toY) {
      pendingChangeMoves++;
      return animateMove(newHolder, fromX, fromY, toX, toY);
    }

    dispatchChangeFinished(newHolder, true);
    return false;
  }

  @Override
  public void runPendingAnimations() {
    if (pendingChangeMoves > 0) {
      pendingChangeMoves = 0;
      long previousMoveDuration = getMoveDuration();
      setMoveDuration(getChangeDuration());
      super.runPendingAnimations();
      setMoveDuration(previousMoveDuration);
    } else {
      super.runPendingAnimations();
    }
  }

  @Override
  public boolean canReuseUpdatedViewHolder(@NonNull RecyclerView.ViewHolder viewHolder, @NonNull List<Object> payloads) {
    return true;
  }
}
