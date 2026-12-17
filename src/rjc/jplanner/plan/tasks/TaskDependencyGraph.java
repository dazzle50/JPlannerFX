/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.tasks;

import java.util.IdentityHashMap;
import java.util.function.BiConsumer;

/*************************************************************************************************/
/****************** Validate staged task links and recover independent dependencies ***************/
/*************************************************************************************************/

final class TaskDependencyGraph
{
  private final Predecessors[] m_rows;         // staged predecessor fields in saved row order
  private final int[][]        m_targets;      // predecessor nodes, with permanent outline edges first
  private final int[]          m_outlineEdges; // number of permanent outline edges at the start of each adjacency list
  private final int[]          m_components;   // strongly connected component for each row
  private boolean              m_cyclic;       // whether any component needs cycle repair

  /***************************************** constructor *****************************************/
  TaskDependencyGraph( Tasks tasks, Predecessors[] rows, TaskHierarchy hierarchy )
  {
    // resolve link identities once before walking the graph
    m_rows = rows;
    var indexes = new IdentityHashMap<Task, Integer>();
    var targetsByRow = new int[rows.length][];
    boolean projected = false;
    for ( int row = 0; row < rows.length; row++ )
      if ( !tasks.get( row ).isBlank() )
        indexes.put( tasks.get( row ), row );

    for ( int row = 0; row < rows.length; row++ )
    {
      var links = rows[row];
      if ( links == null )
        continue;
      if ( tasks.get( row ).isBlank() && row != 0 )
        throw new IllegalArgumentException( "Blank task has predecessors at row " + row );

      var targets = new int[links.size()];
      for ( int link = 0; link < targets.length; link++ )
      {
        Integer target = indexes.get( links.get( link ).task );
        if ( target == null )
          throw new IllegalArgumentException( "Predecessor of row " + row + " is not an active task" );
        projected |= hierarchy.hasChildren( row ) || hierarchy.hasChildren( target );
        targets[link] = target;
      }
      targetsByRow[row] = targets;
    }

    // use the original leaf-only graph unless a saved link touches an outline summary
    if ( !projected )
    {
      m_targets = targetsByRow;
      m_outlineEdges = new int[rows.length];
      m_components = new int[rows.length];
      return;
    }

    int[] sourceNodes = new int[rows.length];
    int nodeCount = rows.length;
    for ( int row = 0; row < rows.length; row++ )
      sourceNodes[row] = row > 0 && hierarchy.hasChildren( row ) ? nodeCount++ : row;

    // follow predecessors backwards: child inputs reach parent inputs, parent outputs reach child outputs
    m_targets = new int[nodeCount][];
    m_outlineEdges = new int[nodeCount];
    m_components = new int[nodeCount];
    for ( int row = 1; row < rows.length; row++ )
    {
      int parent = hierarchy.getParentIndex( row );
      if ( parent > 0 )
      {
        m_outlineEdges[row]++;
        m_outlineEdges[sourceNodes[parent]]++;
      }
    }
    for ( int node = 0; node < nodeCount; node++ )
    {
      int[] links = node < rows.length ? targetsByRow[node] : null;
      int fixed = m_outlineEdges[node];
      if ( fixed != 0 || links != null )
        m_targets[node] = new int[fixed + ( links == null ? 0 : links.length )];
      if ( links != null )
        for ( int link = 0; link < links.length; link++ )
          m_targets[node][fixed + link] = sourceNodes[links[link]];
    }
    var next = new int[nodeCount];
    for ( int row = 1; row < rows.length; row++ )
    {
      int parent = hierarchy.getParentIndex( row );
      if ( parent > 0 )
      {
        m_targets[row][next[row]++] = parent;
        int output = sourceNodes[parent];
        m_targets[output][next[output]++] = sourceNodes[row];
      }
    }
  }

  /******************************************* recover *******************************************/
  Predecessors[] recover( BiConsumer<Integer, Dependency> rejected )
  {
    // retain all links in an acyclic graph after one pass, and repair only within cyclic components
    findComponents();
    if ( !m_cyclic )
      return m_rows;

    var accepted = m_rows.clone();
    int[] kept = m_outlineEdges.clone();
    int[] pending = new int[m_targets.length];
    boolean[] visited = new boolean[m_targets.length];
    for ( int row = 0; row < m_rows.length; row++ )
    {
      var targets = m_targets[row];
      if ( m_rows[row] == null )
        continue;

      // try links in saved order, using only previously accepted links to detect a closed cycle
      Dependency[] retained = null;
      int first = m_outlineEdges[row];
      for ( int link = first; link < targets.length; link++ )
      {
        int target = targets[link];
        if ( m_components[row] == m_components[target] && reaches( target, row, kept, pending, visited ) )
        {
          if ( retained == null )
          {
            retained = new Dependency[targets.length - first - 1];
            for ( int earlier = 0; earlier < kept[row] - first; earlier++ )
              retained[earlier] = m_rows[row].get( earlier );
          }
          rejected.accept( row, m_rows[row].get( link - first ) );
        }
        else
        {
          if ( retained != null )
            retained[kept[row] - first] = m_rows[row].get( link - first );
          targets[kept[row]++] = target;
        }
      }
      if ( retained != null )
        accepted[row] = m_rows[row].retain( retained, kept[row] - first );
    }
    return accepted;
  }

  /*************************************** findComponents ****************************************/
  private void findComponents()
  {
    // Tarjan's traversal uses row stacks so long valid chains do not exhaust the Java stack
    int[] discovery = new int[m_targets.length];
    int[] low = new int[m_targets.length];
    int[] nextLink = new int[m_targets.length];
    int[] path = new int[m_targets.length];
    int[] unassigned = new int[m_targets.length];
    int discovered = 0;
    int pathSize = 0;
    int unassignedSize = 0;

    for ( int start = 0; start < m_targets.length; start++ )
    {
      if ( discovery[start] != 0 || m_targets[start] == null )
        continue;

      path[pathSize++] = start;
      while ( pathSize != 0 )
      {
        int row = path[pathSize - 1];
        if ( discovery[row] == 0 )
        {
          low[row] = discovery[row] = ++discovered;
          unassigned[unassignedSize++] = row;
        }

        int[] targets = m_targets[row];
        if ( targets != null && nextLink[row] < targets.length )
        {
          int target = targets[nextLink[row]++];
          if ( discovery[target] == 0 )
            path[pathSize++] = target;
          else if ( m_components[target] == 0 )
            low[row] = Math.min( low[row], discovery[target] );
          m_cyclic |= target == row;
          continue;
        }

        // close a component at the first discovered row that can reach all its members
        if ( low[row] == discovery[row] )
        {
          int member;
          do
          {
            member = unassigned[--unassignedSize];
            m_components[member] = discovery[row];
            m_cyclic |= member != row;
          }
          while ( member != row );
        }

        pathSize--;
        if ( pathSize != 0 )
        {
          int parent = path[pathSize - 1];
          low[parent] = Math.min( low[parent], low[row] );
        }
      }
    }
  }

  /******************************************* reaches *******************************************/
  private boolean reaches( int from, int goal, int[] kept, int[] pending, boolean[] visited )
  {
    // only paths within this original component can close a cycle
    int count = 1;
    pending[0] = from;
    visited[from] = true;
    for ( int index = 0; index < count && !visited[goal]; index++ )
    {
      int row = pending[index];
      for ( int link = 0; link < kept[row]; link++ )
      {
        int target = m_targets[row][link];
        if ( m_components[target] == m_components[goal] && !visited[target] )
        {
          visited[target] = true;
          pending[count++] = target;
        }
      }
    }

    boolean found = visited[goal];
    for ( int index = 0; index < count; index++ )
      visited[pending[index]] = false;
    return found;
  }
}
